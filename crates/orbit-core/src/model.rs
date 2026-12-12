//! Plain data types shared by every layer (and exported to Kotlin/Swift).

use serde::{Deserialize, Serialize};

use crate::crash::MemberCrash;

/// Milliseconds since the Unix epoch. The app supplies time so the core stays
/// deterministic and testable.
pub type Millis = u64;

/// One position fix from the OS location provider.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct LocationFix {
    pub lat: f64,
    pub lon: f64,
    /// Horizontal accuracy radius in metres.
    pub accuracy_m: f32,
    /// Ground speed in m/s, if the OS reported one.
    pub speed_mps: Option<f32>,
    /// Battery percent 0..=100 at time of fix, if known.
    pub battery_pct: Option<u8>,
    pub charging: bool,
    pub timestamp_ms: Millis,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
pub enum MotionState {
    Stationary,
    Walking,
    Cycling,
    Driving,
    Unknown,
}

/// What the person being located is currently sharing. Always visible to them
/// and to the circle: there is no hidden or covert mode.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
pub enum SharingState {
    /// Live location shared with the circle.
    Sharing,
    /// Paused by the user. The circle sees "paused", never a fake location.
    Paused { until_ms: Option<Millis> },
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct Place {
    pub id: String,
    pub name: String,
    pub lat: f64,
    pub lon: f64,
    pub radius_m: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct Member {
    /// Hex-encoded Ed25519 public key; the stable identity of a member.
    pub id: String,
    pub display_name: String,
    pub last_fix: Option<LocationFix>,
    pub sharing: SharingState,
    /// Place id the member is currently inside, if any.
    pub at_place: Option<String>,
    pub sos_active: bool,
    pub last_seen_ms: Option<Millis>,
    pub battery_pct: Option<u8>,
    /// Phone number they chose to share with their circles (for Call / Text).
    pub phone: Option<String>,
    /// Their latest crash alert, if any.
    pub crash: Option<MemberCrash>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct CircleSummary {
    pub id: String,
    pub name: String,
    pub members: Vec<Member>,
    pub places: Vec<Place>,
    /// Key epoch; bumps when someone leaves or is removed.
    pub epoch: u32,
}

/// Something the UI should surface (notification, banner, map update).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Enum))]
pub enum CircleEvent {
    LocationUpdated { circle_id: String, member_id: String, fix: LocationFix },
    Arrived { circle_id: String, member_id: String, place_name: String, at_ms: Millis },
    Left { circle_id: String, member_id: String, place_name: String, at_ms: Millis },
    CheckIn { circle_id: String, member_id: String, message: String, fix: Option<LocationFix> },
    Sos { circle_id: String, member_id: String, fix: Option<LocationFix>, note: String },
    SosCancelled { circle_id: String, member_id: String },
    LowBattery { circle_id: String, member_id: String, battery_pct: u8, last_fix: Option<LocationFix> },
    SharingChanged { circle_id: String, member_id: String, sharing: SharingState },
    MemberJoined { circle_id: String, member_id: String, display_name: String },
    MemberLeft { circle_id: String, member_id: String },
    PlacesChanged { circle_id: String },
    /// Someone asked this device to play a sound (lost-device finding).
    RingRequested { circle_id: String, from_member_id: String },
    /// A member asked for live updates from this device for a while.
    LiveModeRequested { circle_id: String, from_member_id: String, until_ms: Millis },
    /// A member's phone detected a likely car crash and is asking them if they're OK.
    CrashDetected { circle_id: String, member_id: String, fix: Option<LocationFix>, detected_ms: Millis, respond_by_ms: Millis, test: bool },
    /// They answered that they're OK.
    CrashOkay { circle_id: String, member_id: String, test: bool },
    /// They didn't answer in time or asked for help: call them or emergency services.
    CrashNeedsHelp { circle_id: String, member_id: String, fix: Option<LocationFix>, detected_ms: Millis, test: bool },
}
