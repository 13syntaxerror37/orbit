//! Geometry: distances, geofences with hysteresis, and track simplification.

use crate::model::{LocationFix, Place};

const EARTH_RADIUS_M: f64 = 6_371_008.8;

/// Great-circle distance in metres.
/// Web-Mercator tile containing a point at zoom `z`.
pub fn tile_xy(lat: f64, lon: f64, z: u8) -> (u32, u32) {
    let n = (1u64 << z) as f64;
    let lat = lat.clamp(-85.0511, 85.0511).to_radians();
    let x = ((lon + 180.0) / 360.0 * n).floor().clamp(0.0, n - 1.0);
    let y = ((1.0 - (lat.tan() + 1.0 / lat.cos()).ln() / std::f64::consts::PI) / 2.0 * n).floor().clamp(0.0, n - 1.0);
    (x as u32, y as u32)
}

pub fn haversine_m(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    let (p1, p2) = (lat1.to_radians(), lat2.to_radians());
    let dp = (lat2 - lat1).to_radians();
    let dl = (lon2 - lon1).to_radians();
    let a = (dp / 2.0).sin().powi(2) + p1.cos() * p2.cos() * (dl / 2.0).sin().powi(2);
    2.0 * EARTH_RADIUS_M * a.sqrt().asin()
}

pub fn fix_distance_m(a: &LocationFix, b: &LocationFix) -> f64 {
    haversine_m(a.lat, a.lon, b.lat, b.lon)
}

#[derive(Debug, Clone, PartialEq)]
pub enum PlaceTransition {
    Entered(String),
    Exited(String),
}

/// Geofence evaluator with hysteresis so GPS jitter at the edge of a place
/// does not spam arrive/leave alerts.
#[derive(Debug, Default, Clone, serde::Serialize, serde::Deserialize)]
pub struct GeofenceTracker {
    inside: Option<String>,
}

impl GeofenceTracker {
    pub fn current(&self) -> Option<&str> {
        self.inside.as_deref()
    }

    pub fn update(&mut self, fix: &LocationFix, places: &[Place]) -> Vec<PlaceTransition> {
        // Ignore fixes too inaccurate to make a decision.
        if fix.accuracy_m > 250.0 {
            return vec![];
        }
        let acc = fix.accuracy_m as f64;
        let mut out = vec![];

        if let Some(id) = &self.inside {
            match places.iter().find(|p| &p.id == id) {
                Some(p) => {
                    let d = haversine_m(fix.lat, fix.lon, p.lat, p.lon);
                    // Exit needs the whole accuracy circle outside radius + margin.
                    let exit_r = p.radius_m as f64 + margin(p.radius_m);
                    if d - acc > exit_r {
                        out.push(PlaceTransition::Exited(id.clone()));
                        self.inside = None;
                    } else {
                        return out;
                    }
                }
                None => {
                    // Place was deleted while we were inside it.
                    self.inside = None;
                }
            }
        }

        // Enter: the fix centre is inside and the uncertainty is modest
        // relative to the place. Choose the nearest matching place.
        let best = places
            .iter()
            .map(|p| (p, haversine_m(fix.lat, fix.lon, p.lat, p.lon)))
            .filter(|(p, d)| *d <= p.radius_m as f64 && acc <= (p.radius_m as f64).max(50.0) * 1.5)
            .min_by(|a, b| a.1.total_cmp(&b.1));
        if let Some((p, _)) = best {
            self.inside = Some(p.id.clone());
            out.push(PlaceTransition::Entered(p.id.clone()));
        }
        out
    }
}

fn margin(radius_m: f32) -> f64 {
    (radius_m as f64 * 0.25).clamp(25.0, 150.0)
}

/// Douglas–Peucker simplification on fixes (keeps first/last). Used to shrink
/// stored history so it costs less storage and bandwidth.
pub fn simplify(points: &[LocationFix], tolerance_m: f64) -> Vec<LocationFix> {
    if points.len() < 3 {
        return points.to_vec();
    }
    let mut keep = vec![false; points.len()];
    keep[0] = true;
    keep[points.len() - 1] = true;
    let mut stack = vec![(0usize, points.len() - 1)];
    while let Some((s, e)) = stack.pop() {
        if e <= s + 1 {
            continue;
        }
        let (mut idx, mut dmax) = (s, 0.0);
        for i in s + 1..e {
            let d = cross_track_m(&points[i], &points[s], &points[e]);
            if d > dmax {
                dmax = d;
                idx = i;
            }
        }
        if dmax > tolerance_m {
            keep[idx] = true;
            stack.push((s, idx));
            stack.push((idx, e));
        }
    }
    points.iter().zip(keep).filter(|(_, k)| *k).map(|(p, _)| *p).collect()
}

/// Distance from p to segment a-b using a local equirectangular projection
/// (accurate enough at city scale, and cheap).
fn cross_track_m(p: &LocationFix, a: &LocationFix, b: &LocationFix) -> f64 {
    let k = a.lat.to_radians().cos();
    let to_xy = |f: &LocationFix| ((f.lon - a.lon).to_radians() * k * EARTH_RADIUS_M, (f.lat - a.lat).to_radians() * EARTH_RADIUS_M);
    let (px, py) = to_xy(p);
    let (bx, by) = to_xy(b);
    let len2 = bx * bx + by * by;
    if len2 == 0.0 {
        return (px * px + py * py).sqrt();
    }
    let t = ((px * bx + py * by) / len2).clamp(0.0, 1.0);
    let (dx, dy) = (px - t * bx, py - t * by);
    (dx * dx + dy * dy).sqrt()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fix(lat: f64, lon: f64, acc: f32) -> LocationFix {
        LocationFix { lat, lon, accuracy_m: acc, speed_mps: None, battery_pct: None, charging: false, timestamp_ms: 0 }
    }

    #[test]
    fn tile_of_san_francisco() {
        assert_eq!(tile_xy(37.7749, -122.4194, 12), (655, 1583));
    }

    #[test]
    fn haversine_known_distance() {
        // One degree of latitude is ~111.195 km on a spherical Earth.
        let d = haversine_m(10.0, 20.0, 11.0, 20.0);
        assert!((d - 111_195.0).abs() < 10.0, "{d}");
    }

    #[test]
    fn geofence_hysteresis() {
        let home = Place { id: "home".into(), name: "Home".into(), lat: 52.0, lon: 5.0, radius_m: 100.0 };
        let places = vec![home];
        let mut g = GeofenceTracker::default();
        assert_eq!(g.update(&fix(52.0, 5.0, 20.0), &places), vec![PlaceTransition::Entered("home".into())]);
        // ~120 m away: outside radius but inside exit margin -> no exit.
        assert!(g.update(&fix(52.00108, 5.0, 10.0), &places).is_empty());
        // ~500 m away -> exit.
        assert_eq!(g.update(&fix(52.0045, 5.0, 10.0), &places), vec![PlaceTransition::Exited("home".into())]);
    }

    #[test]
    fn simplify_straight_line() {
        let pts: Vec<_> = (0..50).map(|i| fix(52.0 + i as f64 * 0.0001, 5.0, 5.0)).collect();
        assert_eq!(simplify(&pts, 5.0).len(), 2);
    }
}
