//! Messages exchanged inside a circle (always encrypted; see crypto.rs).

use serde::{Deserialize, Serialize};

use crate::model::{LocationFix, Millis, Place, SharingState};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub enum CircleMessage {
    Hello { display_name: String, dh_public: [u8; 32] },
    /// Batched, newest last. Batching = fewer radio wakeups.
    Locations { fixes: Vec<LocationFix> },
    PlaceEvent { place_id: String, entered: bool, at_ms: Millis },
    CheckIn { message: String, fix: Option<LocationFix> },
    Sos { active: bool, fix: Option<LocationFix>, note: String },
    LowBattery { battery_pct: u8, last_fix: Option<LocationFix> },
    Sharing { state: SharingState },
    Places { places: Vec<Place>, version: u64 },
    /// Tell a member's device to ring (it must belong to the same circle).
    Ring { target_member: String },
    /// Live-mode request: "I'm looking at the map, send fresh fixes for a bit".
    Watching { target_member: String, until_ms: Millis },
    Leave,
}

/// Delivered to a member's personal inbox, sealed to their X25519 key.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub enum InboxMessage {
    KeyRotation { circle_id: String, epoch: u32, key: Vec<u8>, from: String },
    Removed { circle_id: String },
}

/// Out-of-band invite (QR code / link). Contains the circle key, so share it
/// only with the person you are inviting. Expires.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Invite {
    pub circle_id: String,
    pub circle_name: String,
    pub epoch: u32,
    pub key: Vec<u8>,
    pub relay: String,
    pub inviter: String,
    pub expires_ms: Millis,
}
