use std::sync::Arc;

use orbit_core::transport::{MemoryTransport, Transport};
use orbit_core::*;

fn tmp(name: &str) -> String {
    let d = std::env::temp_dir().join(format!("orbit-test-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    d.to_string_lossy().into_owned()
}

fn ctx() -> DeviceContext {
    DeviceContext { motion: MotionState::Walking, battery_pct: 80, charging: false, low_power_mode: false, being_watched: false, sos_active: false, app_in_foreground: false }
}

fn fix(lat: f64, lon: f64, t: u64) -> LocationFix {
    LocationFix { lat, lon, accuracy_m: 10.0, speed_mps: Some(1.4), battery_pct: Some(80), charging: false, timestamp_ms: t }
}

#[test]
fn family_circle_end_to_end() {
    let relay: Arc<dyn Transport> = Arc::new(MemoryTransport::default());
    let key = [7u8; 32];
    let alice = OrbitClient::with_transport(&tmp("alice"), &key, "Alice", relay.clone(), "memory:").unwrap();
    let bob = OrbitClient::with_transport(&tmp("bob"), &key, "Bob", relay.clone(), "memory:").unwrap();
    let carol = OrbitClient::with_transport(&tmp("carol"), &key, "Carol", relay.clone(), "memory:").unwrap();
    let t0 = 1_700_000_000_000u64;

    let circle = alice.create_circle("Family".into()).unwrap();
    let school = alice.add_place(circle.clone(), "School".into(), 52.0, 5.0, 150.0).unwrap();
    assert!(!school.is_empty());
    let invite = alice.create_invite(circle.clone(), 3600, t0).unwrap();
    assert!(bob.join_circle(invite.clone(), t0 + 7_200_000).is_err(), "expired invite must fail");
    bob.join_circle(invite.clone(), t0).unwrap();
    carol.join_circle(invite, t0).unwrap();

    bob.sync(t0).unwrap();
    carol.sync(t0).unwrap();
    let ev = alice.sync(t0).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::MemberJoined { display_name, .. } if display_name == "Bob")));
    bob.sync(t0).unwrap(); // receives Alice's hello + places

    let c = &bob.circles()[0];
    assert_eq!(c.members.len(), 3, "{:?}", c.members.iter().map(|m| &m.display_name).collect::<Vec<_>>());
    assert_eq!(c.places.len(), 1);

    // Bob walks into the school geofence -> arrival alert for Alice.
    bob.on_location(fix(52.01, 5.0, t0 + 1000), ctx()).unwrap();
    assert!(bob.on_location(fix(52.0, 5.0, t0 + 60_000), ctx()).unwrap(), "arrival is urgent");
    bob.sync(t0 + 60_000).unwrap();
    let ev = alice.sync(t0 + 61_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::Arrived { place_name, .. } if place_name == "School")), "{ev:?}");
    let bob_member = alice.circles()[0].members.iter().find(|m| m.id == bob.my_id()).cloned().unwrap();
    assert_eq!(bob_member.last_fix.unwrap().lat, 52.0);

    // Pause is visible to the circle; no locations flow while paused.
    bob.pause_sharing(None).unwrap();
    bob.on_location(fix(52.5, 5.5, t0 + 120_000), ctx()).unwrap();
    bob.sync(t0 + 120_000).unwrap();
    let ev = alice.sync(t0 + 121_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::SharingChanged { sharing: SharingState::Paused { .. }, .. })));
    assert!(!ev.iter().any(|e| matches!(e, CircleEvent::LocationUpdated { .. })));

    // SOS goes out even while paused, and cancels.
    bob.start_sos("help".into()).unwrap();
    bob.sync(t0 + 130_000).unwrap();
    let ev = carol.sync(t0 + 131_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::Sos { note, .. } if note == "help")));

    // Ring a lost phone and check-in. Pressing Ring again and again sends one ring.
    assert_eq!(alice.ring_member(circle.clone(), carol.my_id(), t0 + 139_000).unwrap(), 0);
    for i in 1..20u64 {
        assert!(alice.ring_member(circle.clone(), carol.my_id(), t0 + 139_000 + i * 100).unwrap() > 0, "spam press {i} must wait");
    }
    // Even if a modified app sent many, Carol's phone rings once.
    bob.ring_member(circle.clone(), carol.my_id(), t0 + 139_000).unwrap();
    alice.check_in(circle.clone(), "Home safe".into()).unwrap();
    alice.sync(t0 + 140_000).unwrap();
    bob.sync(t0 + 140_000).unwrap();
    let ev = carol.sync(t0 + 141_000).unwrap();
    assert_eq!(ev.iter().filter(|e| matches!(e, CircleEvent::RingRequested { .. })).count(), 1, "one ring at a time");
    assert_eq!(alice.ring_member(circle.clone(), carol.my_id(), t0 + 170_000).unwrap(), 0, "allowed again after 30 s");
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::CheckIn { message, .. } if message == "Home safe")));
    let ev = bob.sync(t0 + 141_000).unwrap();
    assert!(!ev.iter().any(|e| matches!(e, CircleEvent::RingRequested { .. })), "ring targets only Carol");

    // Removing Carol rotates the key: Carol can no longer read the circle.
    alice.remove_member(circle.clone(), carol.my_id()).unwrap();
    alice.sync(t0 + 150_000).unwrap();
    bob.sync(t0 + 151_000).unwrap();
    carol.sync(t0 + 151_000).unwrap();
    assert_eq!(alice.circles()[0].epoch, 1);
    assert_eq!(bob.circles()[0].epoch, 1);
    assert!(carol.circles().is_empty(), "Carol is told she was removed");
    bob.check_in(circle.clone(), "after rotation".into()).unwrap();
    bob.sync(t0 + 160_000).unwrap();
    let ev = alice.sync(t0 + 161_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::CheckIn { message, .. } if message == "after rotation")), "{ev:?}");
}

#[test]
fn state_is_encrypted_at_rest() {
    let dir = tmp("rest");
    let relay: Arc<dyn Transport> = Arc::new(MemoryTransport::default());
    let a = OrbitClient::with_transport(&dir, &[1u8; 32], "Dana", relay.clone(), "memory:").unwrap();
    a.create_circle("Secret circle name".into()).unwrap();
    let id = a.my_id();
    drop(a);
    let raw = std::fs::read(format!("{dir}/orbit.state")).unwrap();
    assert!(!raw.windows(6).any(|w| w == b"Secret"));
    assert!(OrbitClient::with_transport(&dir, &[2u8; 32], "x", relay.clone(), "memory:").is_err());
    let again = OrbitClient::with_transport(&dir, &[1u8; 32], "x", relay, "memory:").unwrap();
    assert_eq!(again.my_id(), id);
    assert_eq!(again.circles()[0].name, "Secret circle name");
}
