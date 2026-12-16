//! Adaptive location policy: the main battery lever.
//!
//! The OS GPS radio and the cellular radio are what drain a phone. This module
//! decides, after every fix, how precise the next fix needs to be, how often to
//! take it, and when to actually upload. The native shell maps the result onto
//! Android's FusedLocationProvider priorities / iOS CLLocationManager settings.

use crate::geo::fix_distance_m;
use crate::model::{LocationFix, Millis, MotionState};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
pub enum Accuracy {
    /// GPS. Only while driving/walking with someone actively watching, or SOS.
    High,
    /// Wi-Fi/cell + occasional GPS (~100 m).
    Balanced,
    /// Cell towers only / OS significant-change service (~1 km). Near-zero cost.
    Low,
    /// Don't request fixes; rely on OS visit/geofence wakeups.
    Passive,
}

#[derive(Debug, Clone, Copy, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LocationPolicy {
    pub accuracy: Accuracy,
    /// Desired interval between fixes.
    pub interval_s: u32,
    /// Ignore movement smaller than this (OS distance filter).
    pub distance_filter_m: f32,
    /// Hold updates and send them together at most this often (radio batching).
    pub upload_every_s: u32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct DeviceContext {
    pub motion: MotionState,
    pub battery_pct: u8,
    pub charging: bool,
    /// OS Low Power Mode / Battery Saver.
    pub low_power_mode: bool,
    /// Someone in a circle has the live map open on this member (on-demand live mode).
    pub being_watched: bool,
    pub sos_active: bool,
    pub app_in_foreground: bool,
}

/// How often a phone that stands still checks whether it has moved.
pub const HOURLY_CHECK_S: u32 = 3600;

/// Movement smaller than this is never sent: GPS wobble while you sit still
/// (or when you open the app) is not news to your circle.
const MIN_MOVE_M: f64 = 30.0;

pub fn policy_for(ctx: &DeviceContext) -> LocationPolicy {
    use Accuracy::*;
    if ctx.sos_active {
        return LocationPolicy { accuracy: High, interval_s: 5, distance_filter_m: 0.0, upload_every_s: 5 };
    }
    let mut p = match ctx.motion {
        // Standing still: no GPS at all. The app checks once an hour (a cheap
        // Wi-Fi/cell fix, only while online) whether you have moved.
        MotionState::Stationary => LocationPolicy { accuracy: Passive, interval_s: HOURLY_CHECK_S, distance_filter_m: 150.0, upload_every_s: HOURLY_CHECK_S },
        MotionState::Walking => LocationPolicy { accuracy: Balanced, interval_s: 60, distance_filter_m: 40.0, upload_every_s: 180 },
        MotionState::Cycling => LocationPolicy { accuracy: Balanced, interval_s: 30, distance_filter_m: 60.0, upload_every_s: 120 },
        MotionState::Driving => LocationPolicy { accuracy: Balanced, interval_s: 20, distance_filter_m: 150.0, upload_every_s: 120 },
        MotionState::Unknown => LocationPolicy { accuracy: Low, interval_s: 300, distance_filter_m: 100.0, upload_every_s: 600 },
    };
    if ctx.being_watched || ctx.app_in_foreground {
        // Live mode: only while someone is looking. Expires on the watcher side.
        // With the map open, always use GPS (the screen is on anyway): Balanced
        // switches GPS off, and where there is no Wi-Fi/cell location (emulator,
        // countryside) a phone that stood still would never see itself move.
        p.accuracy = if matches!(ctx.motion, MotionState::Stationary) && !ctx.app_in_foreground { Balanced } else { High };
        p.interval_s = p.interval_s.min(10);
        p.distance_filter_m = p.distance_filter_m.min(10.0);
        p.upload_every_s = p.upload_every_s.min(10);
    }
    if ctx.charging {
        return p; // power is free
    }
    if ctx.low_power_mode || ctx.battery_pct <= 20 {
        p.accuracy = match p.accuracy {
            High => Balanced,
            Balanced => Low,
            other => other,
        };
        p.interval_s = p.interval_s.saturating_mul(2);
        p.upload_every_s = p.upload_every_s.saturating_mul(2).max(60);
    }
    if ctx.battery_pct <= 10 {
        p.accuracy = if p.accuracy == Passive { Passive } else { Low };
        p.interval_s = p.interval_s.max(900);
        p.upload_every_s = p.upload_every_s.max(1800);
    }
    p
}

/// Decides whether a new fix is worth keeping and when the outbox should flush.
#[derive(Debug, Default, Clone, serde::Serialize, serde::Deserialize)]
pub struct UploadGate {
    last_sent: Option<LocationFix>,
    last_flush_ms: Millis,
}

impl UploadGate {
    /// Is this fix materially new compared with what the circle already has?
    /// Only real movement counts: if you haven't moved, nothing is sent, no
    /// matter how often the app is opened or how much time has passed. (A
    /// much sharper fix still goes out once if the last one was very rough.)
    pub fn is_significant(&self, fix: &LocationFix, policy: &LocationPolicy) -> bool {
        match &self.last_sent {
            None => true,
            Some(prev) => {
                let moved = fix_distance_m(prev, fix);
                let threshold = (policy.distance_filter_m as f64).max(fix.accuracy_m as f64).max(MIN_MOVE_M);
                let rough_before = prev.accuracy_m > 500.0 && fix.accuracy_m * 4.0 < prev.accuracy_m;
                moved > threshold || rough_before
            }
        }
    }

    pub fn should_flush(&self, now_ms: Millis, policy: &LocationPolicy, urgent: bool) -> bool {
        urgent || now_ms.saturating_sub(self.last_flush_ms) >= policy.upload_every_s as u64 * 1000
    }

    pub fn mark_sent(&mut self, fix: Option<LocationFix>, now_ms: Millis) {
        if fix.is_some() {
            self.last_sent = fix;
        }
        self.last_flush_ms = now_ms;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ctx(motion: MotionState, battery: u8) -> DeviceContext {
        DeviceContext { motion, battery_pct: battery, charging: false, low_power_mode: false, being_watched: false, sos_active: false, app_in_foreground: false }
    }

    #[test]
    fn stationary_is_passive() {
        assert_eq!(policy_for(&ctx(MotionState::Stationary, 80)).accuracy, Accuracy::Passive);
    }

    #[test]
    fn low_battery_backs_off() {
        let p = policy_for(&ctx(MotionState::Driving, 8));
        assert_eq!(p.accuracy, Accuracy::Low);
        assert!(p.upload_every_s >= 1800);
    }

    #[test]
    fn open_map_keeps_gps_on_when_standing_still() {
        let mut c = ctx(MotionState::Stationary, 80);
        c.app_in_foreground = true;
        assert_eq!(policy_for(&c).accuracy, Accuracy::High);
        c.app_in_foreground = false;
        c.being_watched = true;
        assert_eq!(policy_for(&c).accuracy, Accuracy::Balanced);
    }

    fn fix(lat: f64, acc: f32, t: u64) -> LocationFix {
        LocationFix { lat, lon: 4.9, accuracy_m: acc, speed_mps: None, battery_pct: None, charging: false, timestamp_ms: t }
    }

    #[test]
    fn standing_still_sends_nothing_however_long_or_often_the_app_opens() {
        let mut g = UploadGate::default();
        let open = policy_for(&DeviceContext { app_in_foreground: true, ..ctx(MotionState::Stationary, 80) });
        g.mark_sent(Some(fix(52.0, 20.0, 0)), 0);
        // Hours later, GPS wobbling by ~15 m, sharper than before: nothing new.
        assert!(!g.is_significant(&fix(52.000_14, 5.0, 6 * 3_600_000), &open));
        // Actually moved 300 m: sent.
        assert!(g.is_significant(&fix(52.0027, 20.0, 6 * 3_600_000), &open));
        assert_eq!(policy_for(&ctx(MotionState::Stationary, 80)).interval_s, 3600);
    }

    #[test]
    fn sos_overrides_everything() {
        let mut c = ctx(MotionState::Stationary, 5);
        c.sos_active = true;
        assert_eq!(policy_for(&c).accuracy, Accuracy::High);
    }
}
