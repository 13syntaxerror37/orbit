//! A scripted second phone for end-to-end tests: it joins circles, drives
//! routes, has crashes and reports what it sees, through the same relay the
//! app under test uses. Used by the Android emulator and iOS simulator tests.
//!
//! friend <data-dir> <relay> <command> [args]
//!   create <name> [phone]   create a circle, print its invite
//!   join <invite>
//!   drive <lat> <lon> <mins> post a drive north at ~13 m/s that ended now,
//!                            with a 6-minute stop before and after
//!   crash                    real crash alert (not a test) at the last position
//!   ok                       answer "I'm OK"
//!   ring <name>              ring that member's phone (in every shared circle)
//!   sync
//!   status                   print members, positions and trips as JSON

use orbit_core::*;

fn now() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as u64
}

fn ctx(motion: MotionState) -> DeviceContext {
    DeviceContext { motion, battery_pct: 64, charging: false, low_power_mode: false, being_watched: false, sos_active: false, app_in_foreground: true }
}

fn fix(lat: f64, lon: f64, speed: f32, t: u64) -> LocationFix {
    LocationFix { lat, lon, accuracy_m: 5.0, speed_mps: Some(speed), battery_pct: Some(64), charging: false, timestamp_ms: t }
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    if a.len() < 4 {
        eprintln!("usage: friend <data-dir> <relay> <command> [args]");
        std::process::exit(2);
    }
    let name = std::env::var("ORBIT_NAME").unwrap_or_else(|_| "Sam Friend".into());
    let c = OrbitClient::open(a[1].clone(), vec![7u8; 32], name, a[2].clone()).expect("open");
    let arg = |i: usize| a.get(i).cloned().unwrap_or_default();
    match a[3].as_str() {
        "create" => {
            let id = c.create_circle(arg(4)).unwrap();
            if !arg(5).is_empty() {
                c.set_my_phone(Some(arg(5))).unwrap();
            }
            c.sync(now()).unwrap();
            println!("{}", c.create_invite(id, 86_400, now()).unwrap());
        }
        "join" => {
            c.join_circle(arg(4), now()).unwrap();
            c.sync(now()).unwrap();
        }
        "drive" => {
            let (lat0, lon0): (f64, f64) = (arg(4).parse().unwrap(), arg(5).parse().unwrap());
            let mins: u64 = arg(6).parse().unwrap_or(5);
            let end = now();
            let start = end - (mins + 12) * 60_000;
            let mut t = start;
            let mut lat = lat0;
            while t < start + 6 * 60_000 {
                c.on_location(fix(lat, lon0, 0.0, t), ctx(MotionState::Stationary)).unwrap();
                t += 30_000;
            }
            while t < start + (6 + mins) * 60_000 {
                lat += 13.0 * 5.0 / 111_195.0;
                c.on_location(fix(lat, lon0, 13.0, t), ctx(MotionState::Driving)).unwrap();
                c.sync(t).unwrap();
                t += 5_000;
            }
            while t <= end {
                c.on_location(fix(lat, lon0, 0.0, t), ctx(MotionState::Stationary)).unwrap();
                t += 30_000;
            }
            c.sync(end).unwrap();
        }
        "crash" => {
            // A 120 ms crash pulse at speed, 31 s ago, then stopped.
            let t0 = now() - 40_000;
            let last = c.my_history(0, 0.0).last().copied().unwrap_or(fix(37.7749, -122.4194, 0.0, t0));
            c.on_location(fix(last.lat, last.lon, 15.0, t0), ctx(MotionState::Driving)).unwrap();
            let impact = t0 + 2_000;
            let samples: Vec<AccelSample> = (0..80u64)
                .map(|i| {
                    let t = impact - 400 + i * 10;
                    let g = if t >= impact && t < impact + 120 { 1.0 + 8.0 * (std::f32::consts::PI * (t - impact) as f32 / 120.0).sin() } else { 1.0 };
                    AccelSample { t_ms: t, g }
                })
                .collect();
            c.on_acceleration(samples, impact + 400).unwrap();
            c.on_location(fix(last.lat, last.lon, 0.0, impact + 6_000), ctx(MotionState::Stationary)).unwrap();
            let tick = c.crash_tick(now()).unwrap();
            assert!(matches!(tick, CrashTick::Detected { .. }), "crash not detected: {tick:?}");
            c.sync(now()).unwrap();
            println!("crash alert sent");
        }
        "ok" => {
            c.crash_im_ok().unwrap();
            c.sync(now()).unwrap();
        }
        "sync" => {
            c.sync(now()).unwrap();
        }
        "ring" => {
            c.sync(now()).unwrap();
            for ci in c.circles() {
                for m in ci.members.iter().filter(|m| m.display_name == arg(4)) {
                    c.ring_member(ci.id.clone(), m.id.clone(), now()).unwrap();
                }
            }
            c.sync(now()).unwrap();
        }
        "rings" => {
            // How many "ring this phone" requests arrived.
            let ev = c.sync(now()).unwrap();
            println!("{}", ev.iter().filter(|e| matches!(e, orbit_core::CircleEvent::RingRequested { .. })).count());
        }
        "status" => {
            c.sync(now()).unwrap();
            let circles: Vec<serde_json::Value> = c
                .circles()
                .iter()
                .map(|ci| {
                    let members: Vec<serde_json::Value> = ci
                        .members
                        .iter()
                        .map(|m| {
                            let trips = c.trips(ci.id.clone(), m.id.clone(), now()).unwrap_or_default();
                            serde_json::json!({
                                "name": m.display_name,
                                "me": m.id == c.my_id(),
                                "lat": m.last_fix.map(|f| f.lat),
                                "lon": m.last_fix.map(|f| f.lon),
                                "seen_ms_ago": m.last_seen_ms.map(|s| now().saturating_sub(s)),
                                "phone": m.phone,
                                "crash": m.crash.map(|k| format!("{:?}", k.phase)),
                                "trips": trips.iter().map(|t| serde_json::json!({"km": (t.distance_m / 100.0).round() / 10.0, "ongoing": t.ongoing})).collect::<Vec<_>>(),
                            })
                        })
                        .collect();
                    serde_json::json!({"circle": ci.name, "members": members})
                })
                .collect();
            println!("{}", serde_json::to_string_pretty(&circles).unwrap());
        }
        other => {
            eprintln!("unknown command {other}");
            std::process::exit(2);
        }
    }
}
