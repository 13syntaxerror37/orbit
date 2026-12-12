//! Trip history end to end: one phone drives a route with no OS speed (like
//! the emulator's spoofed GPS), the other phone sees it as a trip built only
//! from the encrypted updates it received. Also checks you appear on your
//! own map.

use std::sync::Arc;

use orbit_core::transport::{MemoryTransport, Transport};
use orbit_core::*;

fn tmp(name: &str) -> String {
    let d = std::env::temp_dir().join(format!("orbit-trips-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    d.to_string_lossy().into_owned()
}

fn ctx(motion: MotionState) -> DeviceContext {
    DeviceContext { motion, battery_pct: 80, charging: false, low_power_mode: false, being_watched: false, sos_active: false, app_in_foreground: true }
}

#[test]
fn friend_sees_my_trip_and_i_see_myself() {
    let relay: Arc<dyn Transport> = Arc::new(MemoryTransport::default());
    let key = [5u8; 32];
    let ana = OrbitClient::with_transport(&tmp("ana"), &key, "Ana", relay.clone(), "memory:").unwrap();
    let ben = OrbitClient::with_transport(&tmp("ben"), &key, "Ben", relay.clone(), "memory:").unwrap();
    let t0 = 1_700_000_000_000u64;
    let circle = ben.create_circle("Family".into()).unwrap();
    ana.join_circle(ben.create_invite(circle.clone(), 3600, t0).unwrap(), t0).unwrap();
    for _ in 0..2 {
        ana.sync(t0).unwrap();
        ben.sync(t0).unwrap();
    }

    // Parked, then drive ~3.6 km north along a street at ~12 m/s, a fix every
    // 5 s with no OS speed, then park again. Sync as the app would.
    let (lat0, lon0) = (37.7749, -122.4194);
    let mut t = t0;
    let mut post = |lat: f64, t: u64, motion| {
        let f = LocationFix { lat, lon: lon0, accuracy_m: 6.0, speed_mps: None, battery_pct: Some(77), charging: false, timestamp_ms: t };
        if ana.on_location(f, ctx(motion)).unwrap() {
            ana.sync(t).unwrap();
        }
    };
    for _ in 0..10 {
        post(lat0, t, MotionState::Stationary);
        t += 30_000;
    }
    let mut lat = lat0;
    for _ in 0..60 {
        lat += 12.0 * 5.0 / 111_195.0;
        post(lat, t, MotionState::Driving);
        t += 5_000;
    }
    for _ in 0..14 {
        post(lat, t, MotionState::Stationary);
        t += 30_000;
    }
    ana.sync(t).unwrap();
    ben.sync(t).unwrap();

    // I see myself.
    let me = ana.circles()[0].members.iter().find(|m| m.id == ana.my_id()).cloned().unwrap();
    assert!(me.last_fix.is_some(), "own location shown on own map");

    // My own trips.
    let mine = ana.trips(circle.clone(), ana.my_id(), t).unwrap();
    assert_eq!(mine.len(), 1, "{mine:#?}");
    assert!(!mine[0].ongoing);
    assert!((mine[0].distance_m - 3_600.0).abs() < 250.0, "{}", mine[0].distance_m);

    // Ben sees Ana's trip from what was shared with him.
    let seen = ben.trips(circle.clone(), ana.my_id(), t).unwrap();
    assert_eq!(seen.len(), 1, "{seen:#?}");
    assert!(seen[0].distance_m > 3_000.0, "{}", seen[0].distance_m);
    assert!(seen[0].top_speed_mps > 9.0 && seen[0].top_speed_mps < 20.0, "{}", seen[0].top_speed_mps);
    assert!(seen[0].path.len() >= 2);

    // A week later it's gone.
    assert!(ben.trips(circle, ana.my_id(), t + 8 * 86_400_000).unwrap().is_empty());
}
