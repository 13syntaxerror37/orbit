//! Crash alert end to end: detection from sensor data, circle alerts with the
//! "unresponsive since" time, escalation after the response window, "I'm OK",
//! phone numbers for Call / Text, and loading a state file from before crash
//! alerts existed.

use std::sync::Arc;

use orbit_core::transport::{MemoryTransport, Transport};
use orbit_core::*;

fn tmp(name: &str) -> String {
    let d = std::env::temp_dir().join(format!("orbit-crash-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    d.to_string_lossy().into_owned()
}

fn ctx(motion: MotionState) -> DeviceContext {
    DeviceContext { motion, battery_pct: 80, charging: false, low_power_mode: false, being_watched: false, sos_active: false, app_in_foreground: false }
}

fn fix(t: u64, speed: f32) -> LocationFix {
    LocationFix { lat: 37.77, lon: -122.41, accuracy_m: 8.0, speed_mps: Some(speed), battery_pct: Some(70), charging: false, timestamp_ms: t }
}

#[test]
fn crash_alert_reaches_circle_and_escalates() {
    let relay: Arc<dyn Transport> = Arc::new(MemoryTransport::default());
    let key = [9u8; 32];
    let dana = OrbitClient::with_transport(&tmp("dana"), &key, "Dana", relay.clone(), "memory:").unwrap();
    let eli = OrbitClient::with_transport(&tmp("eli"), &key, "Eli", relay.clone(), "memory:").unwrap();
    let t0 = 1_700_000_000_000u64;

    let circle = eli.create_circle("Friends".into()).unwrap();
    dana.set_my_phone(Some("+1 (415) 555-0100".into())).unwrap();
    assert!(dana.set_my_phone(Some("call me".into())).is_err());
    dana.join_circle(eli.create_invite(circle, 3600, t0).unwrap(), t0).unwrap();
    dana.sync(t0).unwrap();
    eli.sync(t0).unwrap();
    dana.sync(t0).unwrap();
    eli.sync(t0).unwrap();
    let d = eli.circles()[0].members.iter().find(|m| m.id == dana.my_id()).cloned().unwrap();
    assert_eq!(d.phone.as_deref(), Some("+14155550100"), "phone shared on join for Call / Text");

    // Not driving: accelerometer stays off.
    dana.on_location(fix(t0 + 1_000, 1.0), ctx(MotionState::Walking)).unwrap();
    assert!(!dana.crash_sensing_wanted(t0 + 2_000));

    // Driving at 50 km/h, then an 7 g impact, then the car stops.
    dana.on_location(fix(t0 + 10_000, 14.0), ctx(MotionState::Driving)).unwrap();
    assert!(dana.crash_sensing_wanted(t0 + 11_000));
    let impact = t0 + 20_000;
    // 100 Hz: a 120 ms crash pulse peaking at 7.2 g.
    let samples: Vec<AccelSample> = (0..60u64)
        .map(|i| {
            let t = impact - 200 + i * 10;
            let g = if t >= impact - 60 && t < impact + 60 { 1.0 + 6.2 * (std::f32::consts::PI * (t + 60 - impact) as f32 / 120.0).sin() } else { 1.0 };
            AccelSample { t_ms: t, g }
        })
        .collect();
    assert_eq!(dana.on_acceleration(samples, impact + 500).unwrap(), CrashTick::Idle, "waits to see if the car stopped");
    assert_eq!(dana.location_policy(ctx(MotionState::Driving), impact + 600).accuracy, Accuracy::High, "fresh GPS while checking");
    dana.on_location(fix(impact + 8_000, 0.2), ctx(MotionState::Stationary)).unwrap();
    let detected_at = impact + 30_500;
    let CrashTick::Detected { incident } = dana.crash_tick(detected_at).unwrap() else { panic!("crash not detected") };
    assert!(!incident.test);
    assert_eq!(incident.respond_by_ms, detected_at + 60_000);

    // The circle hears about it, with when it happened.
    dana.sync(detected_at).unwrap();
    let ev = eli.sync(detected_at + 2_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::CrashDetected { detected_ms, test: false, .. } if *detected_ms == detected_at)), "{ev:?}");
    let d = eli.circles()[0].members.iter().find(|m| m.id == dana.my_id()).cloned().unwrap();
    let k = d.crash.unwrap();
    assert_eq!((k.phase, k.detected_ms), (CrashPhase::Checking, detected_at));

    // Ready-made text for "Text 911": what happened, how long, where.
    let cid = eli.circles()[0].id.clone();
    let msg = eli.emergency_message(cid.clone(), dana.my_id(), detected_at + 133_000, Some("Market St & 5th St, San Francisco".into())).unwrap();
    assert!(msg.contains("possible car crash"), "{msg}");
    assert!(msg.contains("Dana"), "{msg}");
    assert!(msg.contains("has not responded for 2 min 13 s"), "{msg}");
    assert!(msg.contains("37.77000, -122.41000"), "{msg}");
    assert!(msg.contains("openstreetmap.org/?mlat=37.77000&mlon=-122.41000"), "{msg}");
    assert!(msg.contains("Near: Market St & 5th St"), "{msg}");
    assert!(msg.contains("+14155550100"), "{msg}");
    assert!(!msg.contains("TEST"));

    // No answer: escalates once the window passes, turning on SOS.
    assert_eq!(dana.crash_tick(detected_at + 59_000).unwrap(), CrashTick::Idle);
    assert!(matches!(dana.crash_tick(detected_at + 60_000).unwrap(), CrashTick::Escalated { .. }));
    assert_eq!(dana.crash_tick(detected_at + 61_000).unwrap(), CrashTick::Idle, "escalates only once");
    assert!(dana.sos_active());
    dana.sync(detected_at + 60_000).unwrap();
    let ev = eli.sync(detected_at + 61_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::CrashNeedsHelp { detected_ms, .. } if *detected_ms == detected_at)), "{ev:?}");
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::Sos { .. })));

    // Later they answer: everyone sees they're OK and SOS ends.
    dana.crash_im_ok().unwrap();
    assert!(!dana.sos_active());
    assert!(dana.crash_incident().is_none());
    dana.sync(detected_at + 90_000).unwrap();
    let ev = eli.sync(detected_at + 91_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::CrashOkay { .. })));
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::SosCancelled { .. })));
    let d = eli.circles()[0].members.iter().find(|m| m.id == dana.my_id()).cloned().unwrap();
    assert_eq!(d.crash.unwrap().phase, CrashPhase::Okay);

    // A test alert is labelled as a test and never turns on SOS.
    assert!(matches!(dana.start_test_crash(t0 + 500_000).unwrap(), CrashTick::Detected { incident } if incident.test));
    assert!(matches!(dana.crash_need_help().unwrap(), CrashTick::Escalated { .. }));
    assert!(!dana.sos_active());
    dana.sync(t0 + 501_000).unwrap();
    let ev = eli.sync(t0 + 502_000).unwrap();
    assert!(ev.iter().all(|e| !matches!(e, CircleEvent::CrashDetected { test: false, .. } | CircleEvent::CrashNeedsHelp { test: false, .. })));
    dana.crash_im_ok().unwrap();

    // Turned off: no sensing and no detection.
    dana.set_crash_detection(false).unwrap();
    dana.on_location(fix(t0 + 600_000, 20.0), ctx(MotionState::Driving)).unwrap();
    assert!(!dana.crash_sensing_wanted(t0 + 600_001));
}

/// Transport that can be switched off, like a phone with no signal.
struct Flaky { inner: MemoryTransport, up: std::sync::atomic::AtomicBool }
impl Transport for Flaky {
    fn sync(&self, req: &orbit_core::wire::SyncRequest) -> Result<orbit_core::wire::SyncResponse, OrbitError> {
        if self.up.load(std::sync::atomic::Ordering::SeqCst) { self.inner.sync(req) } else { Err(OrbitError::Network("no signal".into())) }
    }
}

#[test]
fn alert_sent_without_signal_arrives_later_with_original_time() {
    let flaky = Arc::new(Flaky { inner: MemoryTransport::default(), up: true.into() });
    let relay: Arc<dyn Transport> = flaky.clone();
    let dir = tmp("offline-hal");
    let hal = OrbitClient::with_transport(&dir, &[1u8; 32], "Hal", relay.clone(), "memory:").unwrap();
    let ivy = OrbitClient::with_transport(&tmp("offline-ivy"), &[1u8; 32], "Ivy", relay.clone(), "memory:").unwrap();
    let t0 = 1_700_000_000_000u64;
    let circle = ivy.create_circle("Trip".into()).unwrap();
    hal.join_circle(ivy.create_invite(circle, 3600, t0).unwrap(), t0).unwrap();
    hal.sync(t0).unwrap();
    ivy.sync(t0).unwrap();

    // No signal: crash, escalation and a long SOS trail all queue up.
    flaky.up.store(false, std::sync::atomic::Ordering::SeqCst);
    let CrashTick::Detected { incident } = hal.start_test_crash(t0 + 1_000).unwrap() else { panic!() };
    assert!(hal.sync(t0 + 1_000).is_err());
    for i in 0..1_000u64 {
        hal.on_location(fix(t0 + 2_000 + i * 5_000, 0.0), ctx(MotionState::Stationary)).unwrap();
    }
    assert!(hal.pending_outgoing() > 0);
    // Survives an app restart while offline.
    drop(hal);
    let hal = OrbitClient::with_transport(&dir, &[1u8; 32], "Hal", relay.clone(), "memory:").unwrap();
    assert!(hal.pending_outgoing() > 0);

    // Signal returns 40 minutes later: everything goes out, timer counts from the crash.
    flaky.up.store(true, std::sync::atomic::Ordering::SeqCst);
    let later = t0 + 40 * 60_000;
    hal.sync(later).unwrap();
    assert_eq!(hal.pending_outgoing(), 0);
    let ev = ivy.sync(later + 1_000).unwrap();
    assert!(ev.iter().any(|e| matches!(e, CircleEvent::CrashDetected { detected_ms, .. } if *detected_ms == incident.detected_ms)), "{:?}", ev.len());
    let h = ivy.circles()[0].members.iter().find(|m| m.id == hal.my_id()).cloned().unwrap();
    assert_eq!(h.crash.unwrap().detected_ms, t0 + 1_000);
}

#[test]
fn drive_on_after_bump_is_not_a_crash() {
    let relay: Arc<dyn Transport> = Arc::new(MemoryTransport::default());
    let c = OrbitClient::with_transport(&tmp("bump"), &[3u8; 32], "Fay", relay, "memory:").unwrap();
    let t0 = 1_700_000_000_000u64;
    c.on_location(fix(t0, 20.0), ctx(MotionState::Driving)).unwrap();
    c.on_acceleration(vec![AccelSample { t_ms: t0 + 5_000, g: 5.0 }], t0 + 5_000).unwrap();
    c.on_location(fix(t0 + 12_000, 19.0), ctx(MotionState::Driving)).unwrap();
    assert_eq!(c.crash_tick(t0 + 30_000).unwrap(), CrashTick::Idle);
    assert!(c.crash_incident().is_none());
}

#[test]
fn crash_settings_survive_restart() {
    let relay: Arc<dyn Transport> = Arc::new(MemoryTransport::default());
    let dir = tmp("restart");
    {
        let c = OrbitClient::with_transport(&dir, &[5u8; 32], "Gus", relay.clone(), "memory:").unwrap();
        c.set_my_phone(Some("0612345678".into())).unwrap();
        c.set_crash_detection(false).unwrap();
    }
    let c = OrbitClient::with_transport(&dir, &[5u8; 32], "Gus", relay, "memory:").unwrap();
    assert_eq!(c.my_phone().as_deref(), Some("0612345678"));
    assert!(!c.crash_detection_enabled());
}
