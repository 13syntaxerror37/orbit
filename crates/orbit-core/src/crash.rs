//! Car-crash detection, done entirely on the phone.
//!
//! Battery: the apps only switch the accelerometer on while
//! [`CrashDetector::sensing_wanted`] says the phone has recently been moving at
//! driving speed, and they read it in hardware-batched chunks so the CPU can
//! sleep in between. Nothing here touches the network.
//!
//! Detection has two stages, which keeps false alarms (a dropped phone, a
//! pothole) low:
//! 1. **Impact**: an acceleration spike of at least [`IMPACT_G`] while the
//!    phone was travelling at driving speed shortly before.
//! 2. **Stop**: no GPS fix at driving-ish speed between [`SETTLE_MS`] and
//!    [`CONFIRM_MS`] after the impact. If the car simply drives on, the
//!    candidate is dropped silently.

use serde::{Deserialize, Serialize};

use crate::model::{LocationFix, Millis};

/// Peak acceleration (in g, gravity included) that counts as an impact.
/// Everyday driving stays well under 1.5 g; phones in real crashes record 4 g+.
pub const IMPACT_G: f32 = 4.0;
/// At or above this ground speed the phone counts as "in a moving vehicle" (~25 km/h).
pub const DRIVING_MPS: f32 = 7.0;
/// A fix this fast after the impact means the vehicle kept going (~15 km/h).
pub const STILL_MOVING_MPS: f32 = 4.0;
/// The impact must come within this long of the last driving-speed fix.
pub const RECENT_DRIVING_MS: Millis = 90_000;
/// Keep the accelerometer on for this long after the last driving-speed fix
/// (covers traffic lights and slow traffic).
pub const SENSE_AFTER_DRIVING_MS: Millis = 180_000;
/// Ignore fixes this soon after the impact (the car may still be skidding).
pub const SETTLE_MS: Millis = 3_000;
/// Decide after this long whether the vehicle stopped.
pub const CONFIRM_MS: Millis = 20_000;
/// How long the person has to answer "Are you OK?" before the app escalates.
/// Long enough to dismiss a false alarm, short enough to matter if they can't.
pub const RESPONSE_WINDOW_MS: Millis = 60_000;

/// One accelerometer reading: total acceleration magnitude in g (gravity
/// included, so a phone at rest reads about 1.0).
#[derive(Debug, Clone, Copy, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct AccelSample {
    pub t_ms: Millis,
    pub g: f32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct Candidate {
    at_ms: Millis,
    peak_g: f32,
    moving_after: bool,
}

/// Kept in memory only.
#[derive(Debug, Default)]
pub struct CrashDetector {
    last_driving_ms: Option<Millis>,
    candidate: Option<Candidate>,
}

/// A detected crash: when it happened and how hard the impact was.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Detection {
    pub at_ms: Millis,
    pub peak_g: f32,
}

impl CrashDetector {
    pub fn on_fix(&mut self, fix: &LocationFix) {
        let Some(speed) = fix.speed_mps else { return };
        if speed >= DRIVING_MPS {
            self.last_driving_ms = Some(self.last_driving_ms.map_or(fix.timestamp_ms, |t| t.max(fix.timestamp_ms)));
        }
        if let Some(c) = &mut self.candidate {
            let dt = fix.timestamp_ms.saturating_sub(c.at_ms);
            if fix.timestamp_ms > c.at_ms && dt >= SETTLE_MS && dt <= CONFIRM_MS && speed >= STILL_MOVING_MPS {
                c.moving_after = true;
            }
        }
    }

    /// Should the app keep the accelerometer on right now?
    pub fn sensing_wanted(&self, now_ms: Millis) -> bool {
        self.candidate.is_some() || self.last_driving_ms.is_some_and(|t| now_ms.saturating_sub(t) <= SENSE_AFTER_DRIVING_MS)
    }

    /// An impact is being checked: the app should get fresh GPS fixes quickly.
    pub fn checking(&self) -> bool {
        self.candidate.is_some()
    }

    pub fn on_samples(&mut self, samples: &[AccelSample], now_ms: Millis) -> Option<Detection> {
        if self.candidate.is_none() {
            if let Some(peak) = samples.iter().filter(|s| s.g.is_finite()).max_by(|a, b| a.g.total_cmp(&b.g)) {
                let was_driving = self
                    .last_driving_ms
                    .is_some_and(|t| peak.t_ms.saturating_sub(t) <= RECENT_DRIVING_MS && t <= peak.t_ms + SETTLE_MS);
                if peak.g >= IMPACT_G && was_driving {
                    self.candidate = Some(Candidate { at_ms: peak.t_ms, peak_g: peak.g, moving_after: false });
                }
            }
        }
        self.check(now_ms)
    }

    /// Resolve a pending impact once the confirmation window has passed.
    pub fn check(&mut self, now_ms: Millis) -> Option<Detection> {
        let c = self.candidate?;
        if now_ms < c.at_ms + CONFIRM_MS {
            return None;
        }
        self.candidate = None;
        if c.moving_after {
            None
        } else {
            // The vehicle stopped: don't immediately re-trigger on aftershocks.
            self.last_driving_ms = None;
            Some(Detection { at_ms: c.at_ms, peak_g: c.peak_g })
        }
    }
}

/// Where a crash alert stands, as the circle sees it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
pub enum CrashPhase {
    /// Detected; waiting for the person to say whether they're OK.
    Checking,
    /// They said they're OK.
    Okay,
    /// No answer in time, or they asked for help. Call them / emergency services.
    NeedsHelp,
}

/// This phone's own crash alert.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct CrashIncident {
    pub detected_ms: Millis,
    /// Escalates automatically at this time unless the person answers.
    pub respond_by_ms: Millis,
    pub peak_g: f32,
    /// Started from the "Test crash alert" button.
    pub test: bool,
    pub escalated: bool,
}

/// A circle member's crash alert, shown on their card.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct MemberCrash {
    pub phase: CrashPhase,
    /// When their phone detected the crash: the "unresponsive for" timer
    /// counts from here until they answer.
    pub detected_ms: Millis,
    /// When this phone last heard about it.
    pub since_ms: Millis,
    pub respond_by_ms: Millis,
    pub test: bool,
}

/// Result of feeding sensor data or a timer tick to the client.
#[derive(Debug, Clone, PartialEq)]
#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
pub enum CrashTick {
    Idle,
    /// A crash was just detected: show the "Are you OK?" screen with alarm.
    Detected { incident: CrashIncident },
    /// No answer in time (or "Get help" pressed): open the emergency dialer.
    Escalated { incident: CrashIncident },
}

/// Local emergency number for an ISO 3166 country code, falling back to 112
/// (which GSM phones route to emergency services in most of the world).
pub fn emergency_number_for(country_iso: &str) -> &'static str {
    match country_iso.trim().to_ascii_uppercase().as_str() {
        "US" | "CA" | "MX" | "PR" | "GU" | "VI" | "PH" | "PA" | "CR" | "SV" | "GT" | "HN" | "NI" | "DO" | "JM" | "TT" | "BS"
        | "AR" | "PE" | "PY" | "UY" | "BO" | "EC" => "911",
        "GB" | "IE" | "HK" | "MO" | "SG" | "MY" | "BW" | "MU" | "BD" | "GH" | "KE" | "QA" => "999",
        "AU" => "000",
        "NZ" => "111",
        "JP" | "KR" | "TW" => "119",
        "CN" => "120",
        "BR" => "192",
        _ => "112",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fix(t: Millis, speed: f32) -> LocationFix {
        LocationFix { lat: 0.0, lon: 0.0, accuracy_m: 10.0, speed_mps: Some(speed), battery_pct: None, charging: false, timestamp_ms: t }
    }
    fn spike(t: Millis, g: f32) -> Vec<AccelSample> {
        vec![AccelSample { t_ms: t - 20, g: 1.0 }, AccelSample { t_ms: t, g }, AccelSample { t_ms: t + 20, g: 1.1 }]
    }

    #[test]
    fn crash_then_stop_is_detected() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(100_000, 20.0));
        assert!(d.sensing_wanted(150_000));
        assert_eq!(d.on_samples(&spike(110_000, 6.5), 110_100), None, "waits for the stop");
        assert!(d.checking());
        d.on_fix(&fix(118_000, 0.3));
        let det = d.check(130_000).expect("detected");
        assert_eq!(det.at_ms, 110_000);
        assert!(det.peak_g > 6.0);
        assert!(!d.checking());
    }

    #[test]
    fn no_fix_after_impact_still_counts() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 15.0));
        d.on_samples(&spike(30_000, 8.0), 30_000);
        assert!(d.on_samples(&[], 50_000).is_some());
    }

    #[test]
    fn pothole_and_drive_on_is_ignored() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 20.0));
        d.on_samples(&spike(10_000, 5.0), 10_000);
        d.on_fix(&fix(18_000, 19.0));
        assert_eq!(d.check(31_000), None);
        assert!(!d.checking());
    }

    #[test]
    fn dropped_phone_while_walking_is_ignored() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 1.4));
        assert!(!d.sensing_wanted(1_000), "accelerometer stays off when not driving");
        d.on_samples(&spike(5_000, 9.0), 5_000);
        assert!(!d.checking());
        assert_eq!(d.check(60_000), None);
    }

    #[test]
    fn gentle_braking_is_ignored() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 25.0));
        d.on_samples(&spike(10_000, 1.8), 10_000);
        assert!(!d.checking());
    }

    #[test]
    fn sensing_stops_some_minutes_after_driving() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 12.0));
        assert!(d.sensing_wanted(SENSE_AFTER_DRIVING_MS));
        assert!(!d.sensing_wanted(SENSE_AFTER_DRIVING_MS + 1));
    }

    #[test]
    fn emergency_numbers() {
        assert_eq!(emergency_number_for("us"), "911");
        assert_eq!(emergency_number_for("GB"), "999");
        assert_eq!(emergency_number_for("DE"), "112");
        assert_eq!(emergency_number_for("AU"), "000");
        assert_eq!(emergency_number_for(""), "112");
    }
}
