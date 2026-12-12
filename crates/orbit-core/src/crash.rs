//! Car-crash detection, done entirely on the phone.
//!
//! Battery: the apps only switch the accelerometer on while
//! [`CrashDetector::sensing_wanted`] says the phone has recently been moving at
//! driving speed, and they read it in hardware-batched chunks so the CPU can
//! sleep in between. Nothing here touches the network.
//!
//! Detection has several checks, so a dropped phone or a hard stop at a
//! light doesn't set it off:
//! 1. **Impact**: a peak of at least [`IMPACT_G`] *and* acceleration above
//!    [`SUSTAIN_G`] for at least [`SUSTAIN_MS`]. A crash pulse lasts ~70–150 ms;
//!    a phone hitting the floor or the console is a spike of a few ms, and
//!    even emergency braking stays around 1 g.
//! 2. **Not a drop**: no free fall (under [`FREE_FALL_G`] for
//!    [`FREE_FALL_MS`]) just before the impact. A falling phone weighs
//!    nothing on the way down; a phone in a crashing car doesn't.
//! 3. **At speed**: the last GPS fix before the impact, at most
//!    [`RECENT_DRIVING_MS`] old, was at driving speed. Dropping the phone while
//!    stopped or crawling never counts.
//! 4. **Stopped**: no GPS fix at [`STILL_MOVING_MPS`] or faster between
//!    [`SETTLE_MS`] and [`CONFIRM_MS`] after the impact. If the car simply
//!    drives on, the candidate is dropped silently.

use serde::{Deserialize, Serialize};

use crate::model::{LocationFix, Millis};

/// Peak acceleration (in g, gravity included) that counts as an impact.
/// Everyday driving stays well under 1.5 g; phones in real crashes record 4 g+.
pub const IMPACT_G: f32 = 4.0;
/// Around the peak, acceleration must stay at or above this...
pub const SUSTAIN_G: f32 = 3.0;
/// ...for at least this long. Drops and knocks are far shorter.
pub const SUSTAIN_MS: Millis = 40;
/// Below this the phone is falling freely (a phone at rest reads 1 g).
pub const FREE_FALL_G: f32 = 0.4;
/// Free fall this long (a drop of ~5 cm or more) just before the impact means
/// the phone was dropped.
pub const FREE_FALL_MS: Millis = 80;
/// How far before the impact to look for free fall.
pub const FREE_FALL_LOOKBACK_MS: Millis = 1_000;
/// Wait this long after a peak for the rest of the pulse before judging it.
pub const PULSE_WAIT_MS: Millis = 300;
/// At or above this ground speed the phone counts as "in a moving vehicle" (~25 km/h).
pub const DRIVING_MPS: f32 = 7.0;
/// A fix this fast after the impact means the vehicle kept going (~15 km/h).
pub const STILL_MOVING_MPS: f32 = 4.0;
/// The last fix before the impact must be this recent and at driving speed.
pub const RECENT_DRIVING_MS: Millis = 30_000;
/// Keep the accelerometer on for this long after the last driving-speed fix
/// (covers traffic lights and slow traffic).
pub const SENSE_AFTER_DRIVING_MS: Millis = 180_000;
/// Ignore fixes this soon after the impact (the car may still be skidding).
pub const SETTLE_MS: Millis = 3_000;
/// Decide after this long whether the vehicle stopped.
pub const CONFIRM_MS: Millis = 30_000;
/// How long the person has to answer "Are you OK?" before the app escalates.
/// Long enough to dismiss a false alarm, short enough to matter if they can't.
pub const RESPONSE_WINDOW_MS: Millis = 60_000;
/// Accelerometer history kept for judging a pulse.
const HISTORY_MS: Millis = FREE_FALL_LOOKBACK_MS + PULSE_WAIT_MS + 500;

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
    /// Recent fixes (time, speed), oldest first, for "speed just before the impact".
    fixes: Vec<(Millis, f32)>,
    samples: Vec<AccelSample>,
    /// Highest peak over [`IMPACT_G`] still waiting for the rest of its pulse.
    peak: Option<AccelSample>,
    candidate: Option<Candidate>,
}

/// A detected crash: when it happened and how hard the impact was.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Detection {
    pub at_ms: Millis,
    pub peak_g: f32,
}

/// Why an impact was not treated as a crash (for tests and logs).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Rejected {
    TooShort,
    FreeFall,
    NotAtSpeed,
}

impl CrashDetector {
    pub fn on_fix(&mut self, fix: &LocationFix) {
        let Some(speed) = fix.speed_mps else { return };
        if speed >= DRIVING_MPS {
            self.last_driving_ms = Some(self.last_driving_ms.map_or(fix.timestamp_ms, |t| t.max(fix.timestamp_ms)));
        }
        let at = self.fixes.partition_point(|f| f.0 <= fix.timestamp_ms);
        self.fixes.insert(at, (fix.timestamp_ms, speed));
        if self.fixes.len() > 16 {
            self.fixes.remove(0);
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
        self.candidate.is_some()
            || self.peak.is_some()
            || self.last_driving_ms.is_some_and(|t| now_ms.saturating_sub(t) <= SENSE_AFTER_DRIVING_MS)
    }

    /// An impact is being checked: the app should get fresh GPS fixes quickly.
    pub fn checking(&self) -> bool {
        self.candidate.is_some()
    }

    pub fn on_samples(&mut self, samples: &[AccelSample], now_ms: Millis) -> Option<Detection> {
        for s in samples.iter().filter(|s| s.g.is_finite()) {
            let at = self.samples.partition_point(|x| x.t_ms <= s.t_ms);
            self.samples.insert(at, *s);
            if self.candidate.is_none() && s.g >= IMPACT_G && self.peak.is_none_or(|p| s.g > p.g) {
                self.peak = Some(*s);
            }
        }
        if let Some(last) = self.samples.last().map(|s| s.t_ms) {
            let keep_from = last.saturating_sub(HISTORY_MS).min(self.peak.map_or(Millis::MAX, |p| p.t_ms.saturating_sub(FREE_FALL_LOOKBACK_MS)));
            self.samples.retain(|s| s.t_ms >= keep_from);
        }
        self.check(now_ms)
    }

    /// Judge a peak: is it the shape of a crash, at speed?
    pub fn judge(&self, peak: AccelSample) -> Result<(), Rejected> {
        let s = &self.samples;
        let i = s.iter().position(|x| x.t_ms == peak.t_ms && x.g == peak.g).unwrap_or(0);
        // Contiguous run at or above SUSTAIN_G around the peak. Each sample
        // stands for half the gap to its neighbours.
        let (mut a, mut b) = (i, i);
        while a > 0 && s[a - 1].g >= SUSTAIN_G {
            a -= 1;
        }
        while b + 1 < s.len() && s[b + 1].g >= SUSTAIN_G {
            b += 1;
        }
        let half_gap = |j: usize, k: usize| s[j].t_ms.abs_diff(s[k].t_ms) / 2;
        let before = if a > 0 { half_gap(a - 1, a) } else { 0 };
        let after = if b + 1 < s.len() { half_gap(b, b + 1) } else { 0 };
        if s[b].t_ms - s[a].t_ms + before + after < SUSTAIN_MS {
            return Err(Rejected::TooShort);
        }
        // Free fall shortly before the impact: a dropped phone.
        let from = s[a].t_ms.saturating_sub(FREE_FALL_LOOKBACK_MS);
        let mut run_start: Option<Millis> = None;
        for x in s.iter().filter(|x| x.t_ms >= from && x.t_ms < s[a].t_ms) {
            if x.g < FREE_FALL_G {
                let st = *run_start.get_or_insert(x.t_ms);
                if x.t_ms - st >= FREE_FALL_MS {
                    return Err(Rejected::FreeFall);
                }
            } else {
                run_start = None;
            }
        }
        // The last fix before the impact was recent and at driving speed.
        let last = self.fixes.iter().rev().find(|f| f.0 <= peak.t_ms);
        match last {
            Some(&(t, v)) if v >= DRIVING_MPS && peak.t_ms - t <= RECENT_DRIVING_MS => Ok(()),
            _ => Err(Rejected::NotAtSpeed),
        }
    }

    /// Resolve a pending peak once its pulse is complete, and a pending
    /// impact once the confirmation window has passed.
    pub fn check(&mut self, now_ms: Millis) -> Option<Detection> {
        if let Some(p) = self.peak {
            let latest = self.samples.last().map_or(0, |s| s.t_ms).max(now_ms);
            if latest >= p.t_ms + PULSE_WAIT_MS {
                self.peak = None;
                if self.candidate.is_none() && self.judge(p).is_ok() {
                    self.candidate = Some(Candidate { at_ms: p.t_ms, peak_g: p.g, moving_after: false });
                    // Fixes already received for after the impact count too.
                    let after = self.fixes.iter().any(|&(t, v)| t > p.t_ms + SETTLE_MS && t <= p.t_ms + CONFIRM_MS && v >= STILL_MOVING_MPS);
                    if let Some(c) = &mut self.candidate {
                        c.moving_after = after;
                    }
                }
            }
        }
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
            self.samples.clear();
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

    /// 100 Hz recording from `from` to `to`, with acceleration given by `g(t)`.
    fn rec(from: Millis, to: Millis, g: impl Fn(Millis) -> f32) -> Vec<AccelSample> {
        (from..to).step_by(10).map(|t| AccelSample { t_ms: t, g: g(t) }).collect()
    }

    /// Feed a recording in 1-second batches, the way the apps deliver it.
    fn feed(d: &mut CrashDetector, samples: Vec<AccelSample>) -> Option<Detection> {
        let mut out = None;
        for chunk in samples.chunks(100) {
            let now = chunk.last().unwrap().t_ms;
            out = out.or(d.on_samples(chunk, now));
        }
        out
    }

    /// A frontal crash: ~120 ms pulse peaking near 9 g, from road vibration.
    fn crash_at(at: Millis) -> impl Fn(Millis) -> f32 {
        move |t| {
            if t >= at && t < at + 120 {
                let x = (t - at) as f32 / 120.0;
                1.0 + 8.0 * (std::f32::consts::PI * x).sin()
            } else {
                1.0 + 0.05 * ((t / 10) % 3) as f32
            }
        }
    }

    #[test]
    fn crash_then_stop_is_detected() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(100_000, 20.0));
        assert!(d.sensing_wanted(105_000));
        assert_eq!(feed(&mut d, rec(105_000, 112_000, crash_at(110_000))), None, "waits for the stop");
        assert!(d.checking());
        d.on_fix(&fix(118_000, 0.3));
        let det = d.check(141_000).expect("detected");
        assert!(det.at_ms >= 110_000 && det.at_ms < 110_120);
        assert!(det.peak_g > 8.0);
        assert!(!d.checking());
    }

    #[test]
    fn no_fix_after_impact_still_counts() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 15.0));
        feed(&mut d, rec(20_000, 22_000, crash_at(21_000)));
        assert!(d.on_samples(&[], 60_000).is_some());
    }

    #[test]
    fn crash_and_drive_on_is_ignored() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 20.0));
        feed(&mut d, rec(9_000, 11_000, crash_at(10_000)));
        d.on_fix(&fix(18_000, 19.0));
        assert_eq!(d.check(45_000), None);
        assert!(!d.checking());
    }

    #[test]
    fn phone_dropped_in_moving_car_is_ignored() {
        // Falls off the seat (~0.3 s of free fall), hits the floor: a 2-3 ms
        // spike of 12 g, then bounces. The car then stops at a light.
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 18.0));
        let g = |t: Millis| match t {
            5_000..5_300 => 0.05,
            5_300 => 12.0,
            5_310 => 2.5,
            5_320..5_400 => 0.3,
            5_400 => 6.0,
            _ => 1.0,
        };
        assert_eq!(feed(&mut d, rec(4_000, 7_000, g)), None);
        assert!(!d.checking(), "dropped phone not even checked");
        d.on_fix(&fix(15_000, 0.0));
        assert_eq!(d.check(60_000), None);
    }

    #[test]
    fn phone_dropped_with_long_thud_is_still_a_drop() {
        // Even if the landing looks long (soft bag, sampling jitter), free
        // fall right before it gives the drop away.
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 18.0));
        let g = |t: Millis| match t {
            5_000..5_250 => 0.1,
            5_250..5_330 => 5.0,
            _ => 1.0,
        };
        d.on_samples(&rec(4_000, 5_400, g), 5_400);
        assert_eq!(d.judge(AccelSample { t_ms: 5_250, g: 5.0 }), Err(Rejected::FreeFall));
        feed(&mut d, rec(5_400, 7_000, g));
        assert!(!d.checking());
    }

    #[test]
    fn hard_braking_to_a_stop_is_ignored() {
        // Emergency stop from 25 m/s: ~1 g of braking for 2.5 s (1.4 g total
        // with gravity), the phone slides into the console at the end (one
        // 10 ms sample of 5 g), and the car stays stopped.
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 25.0));
        let g = |t: Millis| match t {
            10_000..12_500 => 1.4,
            12_400 => 5.0,
            _ => 1.0,
        };
        let g = move |t| if t == 12_400 { 5.0 } else { g(t) };
        assert_eq!(feed(&mut d, rec(9_000, 14_000, g)), None);
        assert!(!d.checking());
        d.on_fix(&fix(13_000, 0.0));
        d.on_fix(&fix(40_000, 0.0));
        assert_eq!(d.check(60_000), None);
    }

    #[test]
    fn phone_knocked_while_stopped_is_ignored() {
        // A real-looking pulse, but the last fix said the car was stopped.
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 20.0));
        d.on_fix(&fix(20_000, 0.5));
        feed(&mut d, rec(29_000, 31_000, crash_at(30_000)));
        assert!(!d.checking());
        assert_eq!(d.check(90_000), None);
    }

    #[test]
    fn dropped_phone_while_walking_is_ignored() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 1.4));
        assert!(!d.sensing_wanted(1_000), "accelerometer stays off when not driving");
        feed(&mut d, rec(4_000, 7_000, crash_at(5_000)));
        assert!(!d.checking());
        assert_eq!(d.check(60_000), None);
    }

    #[test]
    fn gentle_braking_and_potholes_are_ignored() {
        let mut d = CrashDetector::default();
        d.on_fix(&fix(0, 25.0));
        // Braking at 1.8 g, and a pothole: two 20 ms jolts of 4.5 g.
        let g = |t: Millis| match t {
            10_000..11_000 => 1.8,
            11_500 | 11_510 | 11_700 => 4.5,
            _ => 1.0,
        };
        feed(&mut d, rec(9_000, 13_000, g));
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
