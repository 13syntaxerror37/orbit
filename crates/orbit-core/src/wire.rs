//! Relay wire format, shared with `orbit-relay`. One POST per sync carries
//! every outgoing blob and every mailbox cursor, so a sync is a single Tor
//! round trip (fewer radio wakeups, less battery).

use serde::{Deserialize, Serialize};

pub const SYNC_PATH: &str = "/v1/sync";
pub const TILE_PATH: &str = "/v1/tile";
/// `GET /v1/geocode/{lat}/{lon}` -> UTF-8 street address (relay proxies a
/// Nominatim-compatible service, so the phone never contacts it directly).
pub const GEOCODE_PATH: &str = "/v1/geocode";
pub const MAX_BLOB: usize = 64 * 1024;
pub const MAX_REQUEST: usize = 1024 * 1024;

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct SyncRequest {
    /// (mailbox id, encrypted blob)
    pub posts: Vec<(String, Vec<u8>)>,
    /// (mailbox id, return items with seq > this)
    pub fetch: Vec<(String, u64)>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct SyncResponse {
    /// (mailbox id, seq, blob)
    pub items: Vec<(String, u64, Vec<u8>)>,
}

pub fn valid_mailbox(id: &str) -> bool {
    id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}
