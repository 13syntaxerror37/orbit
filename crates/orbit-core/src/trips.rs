//! Trip history, worked out on the phone from location history it already
//! keeps. Nothing extra is uploaded or stored on the relay: friends' phones
//! build trips from the same end-to-end encrypted location updates they
//! already receive, and keep them for [`TRIP_DAYS`] days.
//!
//! Storage stays small because older history is thinned with Douglas–Peucker
//! (see [`compact`]): a straight stretch of road needs two points, not twenty.

use serde::{Deserialize, Serialize};

use crate::geo::{fix_distance_m, simplify};
use crate::model::{LocationFix, Millis};

/// How long trips are kept and shown.
pub const TRIP_DAYS: u64 = 7;
/// Moving at least this fast (~9 km/h) counts as travelling.
pub const MOVING_MPS: f32 = 2.5;
/// A stop this long ends a trip.
pub const STOP_MS: Millis = 5 * 60_000;
/// Shorter or briefer movements are not trips (walking around a car park).
pub const MIN_TRIP_M: f64 = 400.0;
pub const MIN_TRIP_MS: Millis = 60_000;
/// History older than this is thinned.
pub const COMPACT_AFTER_MS: Millis = 60 * 60_000;
/// Thinning tolerance: points within this of the simplified line are dropped.
pub const COMPACT_TOLERANCE_M: f64 = 10.0;

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct TripPoint {
    pub lat: f64,
    pub lon: f64,
    pub t_ms: Millis,
}

/// One trip: from setting off to stopping for a while.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct Trip {
    pub start_ms: Millis,
    pub end_ms: Millis,
    pub distance_m: f64,
    pub top_speed_mps: f32,
    /// Simplified route, for drawing on the map.
    pub path: Vec<TripPoint>,
    /// Still under way (no long stop yet).
    pub ongoing: bool,
}

/// Speed at each fix: what the OS reported, else derived from the previous fix.
fn speeds(fixes: &[LocationFix]) -> Vec<f32> {
    fixes
        .iter()
        .enumerate()
        .map(|(i, f)| {
            let derived = (i > 0).then(|| {
                let p = &fixes[i - 1];
                let dt = f.timestamp_ms.saturating_sub(p.timestamp_ms) as f64 / 1000.0;
                if dt > 0.0 { (fix_distance_m(p, f) / dt) as f32 } else { 0.0 }
            });
            match (f.speed_mps, derived) {
                (Some(s), _) if s.is_finite() && s >= 0.0 => s,
                (_, Some(d)) => d,
                _ => 0.0,
            }
        })
        .collect()
}

/// Split location history (oldest first) into trips, newest first.
pub fn trips(history: &[LocationFix], since_ms: Millis, now_ms: Millis) -> Vec<Trip> {
    let fixes: Vec<LocationFix> = history.iter().filter(|f| f.timestamp_ms >= since_ms && f.accuracy_m <= 200.0).copied().collect();
    let sp = speeds(&fixes);
    let mut out = vec![];
    let mut start: Option<usize> = None;
    // Last index that was moving, within the current trip.
    let mut last_moving = 0usize;
    for i in 0..fixes.len() {
        let moving = sp[i] >= MOVING_MPS;
        match start {
            None if moving => {
                // The trip starts at the fix before we were seen moving.
                start = Some(i.saturating_sub(1));
                last_moving = i;
            }
            Some(s) => {
                if moving {
                    // A long silent gap with movement across it still ends the
                    // trip if the gap itself was a stop (thinned history).
                    let gap = fixes[i].timestamp_ms - fixes[last_moving].timestamp_ms;
                    if gap >= STOP_MS && sp[i] < MOVING_MPS * 2.0 && fix_distance_m(&fixes[last_moving], &fixes[i]) / (gap as f64 / 1000.0) < MOVING_MPS as f64 {
                        push(&mut out, &fixes[s..=last_moving.max(s)], &sp[s..=last_moving.max(s)], false);
                        start = Some(i.saturating_sub(1));
                    }
                    last_moving = i;
                } else if fixes[i].timestamp_ms - fixes[last_moving].timestamp_ms >= STOP_MS {
                    // Stopped long enough: the trip ended at the first still fix.
                    let end = (last_moving + 1).min(i);
                    push(&mut out, &fixes[s..=end], &sp[s..=end], false);
                    start = None;
                }
            }
            None => {}
        }
    }
    if let Some(s) = start {
        let end = (last_moving + 1).min(fixes.len() - 1);
        let ongoing = now_ms.saturating_sub(fixes[last_moving].timestamp_ms) < STOP_MS;
        push(&mut out, &fixes[s..=end], &sp[s..=end], ongoing);
    }
    out.reverse();
    out
}

fn push(out: &mut Vec<Trip>, f: &[LocationFix], sp: &[f32], ongoing: bool) {
    if f.len() < 2 {
        return;
    }
    let distance_m: f64 = f.windows(2).map(|w| fix_distance_m(&w[0], &w[1])).sum();
    let (start_ms, end_ms) = (f[0].timestamp_ms, f[f.len() - 1].timestamp_ms);
    if !ongoing && (distance_m < MIN_TRIP_M || end_ms - start_ms < MIN_TRIP_MS) {
        return;
    }
    if ongoing && distance_m < MIN_TRIP_M / 2.0 {
        return;
    }
    // Ignore GPS jumps when reporting top speed (over ~300 km/h is a glitch).
    let top_speed_mps = sp.iter().skip(1).copied().filter(|s| *s < 85.0).fold(0.0, f32::max);
    let path = simplify(f, COMPACT_TOLERANCE_M).iter().map(|p| TripPoint { lat: p.lat, lon: p.lon, t_ms: p.timestamp_ms }).collect();
    out.push(Trip { start_ms, end_ms, distance_m, top_speed_mps, path, ongoing });
}

/// Thin history older than [`COMPACT_AFTER_MS`] so a week of it stays small.
/// Stops are kept (first and last fix of each stop survive), so trips still
/// split in the same places afterwards.
pub fn compact(history: &mut Vec<LocationFix>, now_ms: Millis) {
    let cutoff = now_ms.saturating_sub(COMPACT_AFTER_MS);
    let old = history.partition_point(|f| f.timestamp_ms < cutoff);
    if old < 3 {
        return;
    }
    let sp = speeds(&history[..old]);
    let mut kept: Vec<LocationFix> = Vec::with_capacity(old);
    let mut run_start = 0usize;
    // Simplify each moving run separately; keep both ends of every still run.
    for i in 1..=old {
        let boundary = i == old || (sp[i] >= MOVING_MPS) != (sp[run_start] >= MOVING_MPS);
        if boundary {
            let run = &history[run_start..i];
            if sp[run_start] >= MOVING_MPS {
                kept.extend(simplify(run, COMPACT_TOLERANCE_M));
            } else {
                kept.push(run[0]);
                if run.len() > 1 {
                    kept.push(run[run.len() - 1]);
                }
            }
            run_start = i;
        }
    }
    kept.dedup_by_key(|f| f.timestamp_ms);
    if kept.len() < old {
        history.splice(..old, kept);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fix(t: Millis, lat: f64, lon: f64, speed: Option<f32>) -> LocationFix {
        LocationFix { lat, lon, accuracy_m: 8.0, speed_mps: speed, battery_pct: None, charging: false, timestamp_ms: t }
    }

    /// Drive north at `v` m/s from (lat0, lon0) for `secs`, a fix every `every` s.
    fn drive(t0: Millis, lat0: f64, lon0: f64, v: f64, secs: u64, every: u64, speed: bool) -> Vec<LocationFix> {
        (0..=secs / every)
            .map(|k| {
                let t = k * every;
                fix(t0 + t * 1000, lat0 + v * t as f64 / 111_195.0, lon0, speed.then_some(v as f32))
            })
            .collect()
    }

    fn stay(t0: Millis, lat: f64, lon: f64, secs: u64, every: u64) -> Vec<LocationFix> {
        (0..=secs / every).map(|k| fix(t0 + k * every * 1000, lat, lon, Some(0.0))).collect()
    }

    #[test]
    fn two_drives_with_a_stop_are_two_trips() {
        let mut h = stay(0, 37.0, -122.0, 600, 60);
        let d1 = drive(601_000, 37.0, -122.0, 15.0, 600, 20, true); // 9 km
        let end1 = *d1.last().unwrap();
        h.extend(d1);
        h.extend(stay(end1.timestamp_ms + 60_000, end1.lat, end1.lon, 1800, 60));
        let t2 = end1.timestamp_ms + 1_900_000;
        h.extend(drive(t2, end1.lat, end1.lon, 10.0, 300, 20, true)); // 3 km
        let now = t2 + 300_000 + 60_000;
        let ts = trips(&h, 0, now);
        assert_eq!(ts.len(), 2, "{ts:#?}");
        // Newest first; the second is still under way.
        assert!(ts[0].ongoing);
        assert!((ts[0].distance_m - 3_000.0).abs() < 150.0, "{}", ts[0].distance_m);
        assert!(!ts[1].ongoing);
        assert!((ts[1].distance_m - 9_000.0).abs() < 200.0, "{}", ts[1].distance_m);
        assert!((ts[1].top_speed_mps - 15.0).abs() < 0.5);
        assert!(ts[1].path.len() <= 4, "a straight road needs few points: {}", ts[1].path.len());
    }

    #[test]
    fn works_without_os_speed() {
        // Emulators and some phones report no speed: it's derived from positions.
        let mut h = stay(0, 40.0, -74.0, 300, 60);
        h.extend(drive(301_000, 40.0, -74.0, 12.0, 240, 10, false));
        let last = *h.last().unwrap();
        h.extend(stay(last.timestamp_ms + 30_000, last.lat, last.lon, 600, 60).into_iter().map(|mut f| {
            f.speed_mps = None;
            f
        }));
        let ts = trips(&h, 0, last.timestamp_ms + 700_000);
        assert_eq!(ts.len(), 1);
        assert!(!ts[0].ongoing);
        assert!((ts[0].top_speed_mps - 12.0).abs() < 1.0);
    }

    #[test]
    fn short_moves_and_gps_jitter_are_not_trips() {
        let mut h = stay(0, 51.5, -0.1, 600, 60);
        // A 150 m walk to the shop and back.
        h.extend(drive(601_000, 51.5, -0.1, 3.0, 50, 10, true));
        // A single wild GPS jump.
        h.push(fix(1_000_000, 51.6, -0.1, None));
        h.extend(stay(1_010_000, 51.5, -0.1, 900, 60));
        assert!(trips(&h, 0, 3_000_000).iter().all(|t| t.distance_m >= MIN_TRIP_M), "{:#?}", trips(&h, 0, 3_000_000));
        assert!(trips(&h, 0, 3_000_000).iter().all(|t| t.top_speed_mps < 85.0));
    }

    #[test]
    fn compacting_keeps_trips_and_saves_space() {
        // A week: two commutes a day, a fix every 5 s while driving.
        let mut h = vec![];
        let day = 86_400_000u64;
        for d in 0..7 {
            for (hour, north) in [(8u64, true), (17, false)] {
                let t0 = d * day + hour * 3_600_000;
                let lat0 = if north { 37.0 } else { 37.2 };
                h.extend(stay(t0 - 600_000, lat0, -122.0, 600, 60));
                let v = if north { 14.0 } else { -14.0 };
                h.extend(drive(t0, lat0, -122.0, v, 1_590, 5, true));
                h.extend(stay(t0 + 1_600_000, lat0 + v * 1_590.0 / 111_195.0, -122.0, 900, 60));
            }
        }
        let now = 7 * day;
        let before = trips(&h, 0, now);
        let bytes_before = postcard::to_allocvec(&h).unwrap().len();
        compact(&mut h, now);
        let after = trips(&h, 0, now);
        let bytes_after = postcard::to_allocvec(&h).unwrap().len();
        assert_eq!(before.len(), 14);
        assert_eq!(after.len(), 14, "same trips after thinning");
        for (a, b) in before.iter().zip(&after) {
            assert!((a.distance_m - b.distance_m).abs() < 50.0);
            assert_eq!(a.start_ms / 60_000, b.start_ms / 60_000);
        }
        assert!(bytes_after * 10 < bytes_before, "{bytes_before} -> {bytes_after} bytes");
        println!("week of history: {bytes_before} -> {bytes_after} bytes, {} trips", after.len());
        // Compacting again changes nothing.
        let n = h.len();
        compact(&mut h, now);
        assert_eq!(h.len(), n);
    }
}
