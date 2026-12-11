//! `OrbitClient`: the single object the Android and iOS apps talk to.
//!
//! All methods are synchronous; call them off the main thread (Kotlin
//! `Dispatchers.IO`, Swift `Task.detached`). Time is passed in by the caller.

use std::collections::BTreeMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chacha20poly1305::aead::{Aead, KeyInit};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use rand::RngCore;
use serde::{Deserialize, Serialize};

use crate::crypto::{hex, seal_to, CircleKey, Identity};
use crate::error::OrbitError;
use crate::geo::{simplify, GeofenceTracker, PlaceTransition};
use crate::model::*;
use crate::protocol::{CircleMessage, InboxMessage, Invite};
use crate::scheduler::{policy_for, DeviceContext, LocationPolicy, UploadGate};
use crate::transport::Transport;
use crate::wire::SyncRequest;

const STATE_FILE: &str = "orbit.state";
const MEMBER_HISTORY_MAX: usize = 2_000;

#[derive(Serialize, Deserialize, Clone)]
struct MemberState {
    display_name: String,
    dh_public: Option<[u8; 32]>,
    last_fix: Option<LocationFix>,
    sharing: SharingState,
    at_place: Option<String>,
    sos_active: bool,
    last_seen_ms: Option<Millis>,
    battery_pct: Option<u8>,
    history: Vec<LocationFix>,
}

impl MemberState {
    fn new(name: String, dh: Option<[u8; 32]>) -> Self {
        Self { display_name: name, dh_public: dh, last_fix: None, sharing: SharingState::Sharing, at_place: None, sos_active: false, last_seen_ms: None, battery_pct: None, history: vec![] }
    }
}

#[derive(Serialize, Deserialize)]
struct CircleState {
    id: String,
    name: String,
    key: CircleKey,
    cursor: u64,
    members: BTreeMap<String, MemberState>,
    places: Vec<Place>,
    places_version: u64,
    my_geofence: GeofenceTracker,
    /// Members who asked for live updates, and until when.
    watchers: BTreeMap<String, Millis>,
}

#[derive(Serialize, Deserialize)]
struct State {
    identity: Identity,
    display_name: String,
    relay: String,
    circles: Vec<CircleState>,
    /// (mailbox, blob) waiting to go out on the next sync.
    outbox: Vec<(String, Vec<u8>)>,
    /// Fixes waiting to be batched into one Locations message per circle.
    pending_fixes: Vec<LocationFix>,
    inbox_cursor: u64,
    sharing: SharingState,
    sos: Option<String>,
    my_history: Vec<LocationFix>,
    history_retention_days: u32,
    gate: UploadGate,
    low_battery_sent: bool,
    last_ctx_watched: bool,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Object))]
pub struct OrbitClient {
    state: Mutex<State>,
    transport: Arc<dyn Transport>,
    dir: PathBuf,
    storage_key: [u8; 32],
}

/// Constructors usable only from Rust (tests, CLI, the relay demo).
impl OrbitClient {
    pub fn with_transport(data_dir: &str, storage_key: &[u8], display_name: &str, transport: Arc<dyn Transport>, relay: &str) -> Result<Arc<Self>, OrbitError> {
        let storage_key: [u8; 32] = storage_key.try_into().map_err(|_| OrbitError::Invalid("storage key must be 32 bytes".into()))?;
        let dir = PathBuf::from(data_dir);
        std::fs::create_dir_all(&dir)?;
        let path = dir.join(STATE_FILE);
        let state = if path.exists() {
            load(&path, &storage_key)?
        } else {
            State {
                identity: Identity::generate(),
                display_name: display_name.to_string(),
                relay: relay.to_string(),
                circles: vec![],
                outbox: vec![],
                pending_fixes: vec![],
                inbox_cursor: 0,
                sharing: SharingState::Sharing,
                sos: None,
                my_history: vec![],
                history_retention_days: 30,
                gate: UploadGate::default(),
                low_battery_sent: false,
                last_ctx_watched: false,
            }
        };
        let c = Arc::new(Self { state: Mutex::new(state), transport, dir, storage_key });
        c.save()?;
        Ok(c)
    }

    fn save(&self) -> Result<(), OrbitError> {
        let st = self.state.lock().unwrap();
        save(&self.dir.join(STATE_FILE), &self.storage_key, &st)
    }

    fn mutate<R>(&self, f: impl FnOnce(&mut State) -> Result<R, OrbitError>) -> Result<R, OrbitError> {
        let r = {
            let mut st = self.state.lock().unwrap();
            f(&mut st)?
        };
        self.save()?;
        Ok(r)
    }
}

#[cfg_attr(feature = "ffi", uniffi::export)]
impl OrbitClient {
    /// Open (or create) the client. `storage_key` is 32 random bytes the app
    /// keeps in the Android Keystore / iOS Keychain; it encrypts state at rest.
    /// `relay` is `http://<56-char>.onion` in production.
    #[cfg_attr(feature = "ffi", uniffi::constructor)]
    pub fn open(data_dir: String, storage_key: Vec<u8>, display_name: String, relay: String) -> Result<Arc<Self>, OrbitError> {
        let transport: Arc<dyn Transport> = make_transport(&relay, &data_dir)?;
        Self::with_transport(&data_dir, &storage_key, &display_name, transport, &relay)
    }

    pub fn my_id(&self) -> String {
        self.state.lock().unwrap().identity.public_id()
    }

    pub fn display_name(&self) -> String {
        self.state.lock().unwrap().display_name.clone()
    }

    pub fn sharing_state(&self) -> SharingState {
        self.state.lock().unwrap().sharing.clone()
    }

    pub fn sos_active(&self) -> bool {
        self.state.lock().unwrap().sos.is_some()
    }

    pub fn create_circle(&self, name: String) -> Result<String, OrbitError> {
        self.mutate(|st| {
            let mut idb = [0u8; 16];
            rand::thread_rng().fill_bytes(&mut idb);
            let me = st.identity.public_id();
            let mut members = BTreeMap::new();
            members.insert(me, MemberState::new(st.display_name.clone(), Some(st.identity.dh_public())));
            let c = CircleState { id: hex(&idb), name, key: CircleKey::generate(0), cursor: 0, members, places: vec![], places_version: 0, my_geofence: Default::default(), watchers: Default::default() };
            let id = c.id.clone();
            st.circles.push(c);
            Ok(id)
        })
    }

    /// Returns an invite string to put in a QR code or share privately.
    pub fn create_invite(&self, circle_id: String, valid_for_s: u64, now_ms: u64) -> Result<String, OrbitError> {
        let st = self.state.lock().unwrap();
        let c = find(&st.circles, &circle_id)?;
        let inv = Invite {
            circle_id: c.id.clone(),
            circle_name: c.name.clone(),
            epoch: c.key.epoch,
            key: c.key.key_bytes(),
            relay: st.relay.clone(),
            inviter: st.identity.public_id(),
            expires_ms: now_ms + valid_for_s.min(7 * 86_400) * 1000,
        };
        Ok(format!("orbit1:{}", URL_SAFE_NO_PAD.encode(postcard::to_allocvec(&inv).unwrap())))
    }

    pub fn join_circle(&self, invite: String, now_ms: u64) -> Result<String, OrbitError> {
        let raw = invite.trim().strip_prefix("orbit1:").ok_or_else(|| OrbitError::Invalid("not an Orbit invite".into()))?;
        let bytes = URL_SAFE_NO_PAD.decode(raw).map_err(|_| OrbitError::Invalid("invite is corrupted".into()))?;
        let inv: Invite = postcard::from_bytes(&bytes).map_err(|_| OrbitError::Invalid("invite is corrupted".into()))?;
        if now_ms > inv.expires_ms {
            return Err(OrbitError::Invalid("invite expired".into()));
        }
        self.mutate(|st| {
            if st.circles.iter().any(|c| c.id == inv.circle_id) {
                return Err(OrbitError::Invalid("already in this circle".into()));
            }
            let key = CircleKey::from_parts(inv.epoch, &inv.key)?;
            let mut members = BTreeMap::new();
            members.insert(st.identity.public_id(), MemberState::new(st.display_name.clone(), Some(st.identity.dh_public())));
            st.circles.push(CircleState { id: inv.circle_id.clone(), name: inv.circle_name, key, cursor: 0, members, places: vec![], places_version: 0, my_geofence: Default::default(), watchers: Default::default() });
            let hello = CircleMessage::Hello { display_name: st.display_name.clone(), dh_public: st.identity.dh_public() };
            queue(st, &inv.circle_id, &hello)?;
            let sharing = CircleMessage::Sharing { state: st.sharing.clone() };
            queue(st, &inv.circle_id, &sharing)?;
            Ok(inv.circle_id)
        })
    }

    pub fn leave_circle(&self, circle_id: String) -> Result<(), OrbitError> {
        self.mutate(|st| {
            queue(st, &circle_id, &CircleMessage::Leave)?;
            st.circles.retain(|c| c.id != circle_id);
            Ok(())
        })
    }

    /// Remove someone and rotate the circle key so they can no longer read
    /// anything new. Any member can do this; everyone sees who did it.
    pub fn remove_member(&self, circle_id: String, member_id: String) -> Result<(), OrbitError> {
        self.mutate(|st| {
            let me = st.identity.public_id();
            let c = find_mut(&mut st.circles, &circle_id)?;
            let removed = c.members.remove(&member_id).ok_or_else(|| OrbitError::NotFound("member".into()))?;
            rotate_key(st, &circle_id, &me)?;
            if let Some(dh) = removed.dh_public {
                let blob = seal_to(&dh, &postcard::to_allocvec(&InboxMessage::Removed { circle_id: circle_id.clone() }).unwrap());
                st.outbox.push((crate::crypto::inbox_id_for(&dh), blob));
            }
            Ok(())
        })
    }

    pub fn circles(&self) -> Vec<CircleSummary> {
        let st = self.state.lock().unwrap();
        st.circles.iter().map(summary).collect()
    }

    pub fn add_place(&self, circle_id: String, name: String, lat: f64, lon: f64, radius_m: f32) -> Result<String, OrbitError> {
        if !(20.0..=5_000.0).contains(&radius_m) {
            return Err(OrbitError::Invalid("radius must be 20–5000 m".into()));
        }
        self.mutate(|st| {
            let mut idb = [0u8; 8];
            rand::thread_rng().fill_bytes(&mut idb);
            let id = hex(&idb);
            let c = find_mut(&mut st.circles, &circle_id)?;
            c.places.push(Place { id: id.clone(), name, lat, lon, radius_m });
            c.places_version += 1;
            let msg = CircleMessage::Places { places: c.places.clone(), version: c.places_version };
            queue(st, &circle_id, &msg)?;
            Ok(id)
        })
    }

    pub fn remove_place(&self, circle_id: String, place_id: String) -> Result<(), OrbitError> {
        self.mutate(|st| {
            let c = find_mut(&mut st.circles, &circle_id)?;
            c.places.retain(|p| p.id != place_id);
            c.places_version += 1;
            let msg = CircleMessage::Places { places: c.places.clone(), version: c.places_version };
            queue(st, &circle_id, &msg)
        })
    }

    /// The location policy the native shell should apply right now.
    pub fn location_policy(&self, ctx: DeviceContext, now_ms: u64) -> LocationPolicy {
        let mut st = self.state.lock().unwrap();
        let mut ctx = ctx;
        ctx.sos_active |= st.sos.is_some();
        ctx.being_watched |= st.circles.iter().any(|c| c.watchers.values().any(|u| *u > now_ms));
        st.last_ctx_watched = ctx.being_watched;
        if matches!(st.sharing, SharingState::Paused { .. }) && !ctx.sos_active {
            // Nothing is shared while paused: only keep cheap passive updates
            // so we notice when a timed pause should end.
            return LocationPolicy { accuracy: crate::scheduler::Accuracy::Passive, interval_s: 1800, distance_filter_m: 500.0, upload_every_s: 1800 };
        }
        policy_for(&ctx)
    }

    /// Feed every OS location fix here. Returns true when the app should call
    /// `sync` now (urgent event or batch window elapsed).
    pub fn on_location(&self, fix: LocationFix, ctx: DeviceContext) -> Result<bool, OrbitError> {
        let policy = self.location_policy(ctx, fix.timestamp_ms);
        self.mutate(|st| {
            let now = fix.timestamp_ms;
            // Auto-resume a timed pause.
            if let SharingState::Paused { until_ms: Some(u) } = st.sharing {
                if now >= u {
                    st.sharing = SharingState::Sharing;
                    broadcast(st, &CircleMessage::Sharing { state: SharingState::Sharing })?;
                }
            }
            // Own history stays on this device only.
            st.my_history.push(fix);
            prune_history(&mut st.my_history, st.history_retention_days, now);

            let sharing = matches!(st.sharing, SharingState::Sharing) || st.sos.is_some();
            if !sharing {
                return Ok(false);
            }
            let mut urgent = st.sos.is_some();

            // Geofences are evaluated on-device; only the transition is sent.
            for i in 0..st.circles.len() {
                let places = st.circles[i].places.clone();
                let transitions = st.circles[i].my_geofence.update(&fix, &places);
                let cid = st.circles[i].id.clone();
                for t in transitions {
                    let (place_id, entered) = match t {
                        PlaceTransition::Entered(p) => (p, true),
                        PlaceTransition::Exited(p) => (p, false),
                    };
                    queue(st, &cid, &CircleMessage::PlaceEvent { place_id, entered, at_ms: now })?;
                    urgent = true;
                }
            }

            // Last-gasp: tell the circle where we are before the battery dies.
            match fix.battery_pct {
                Some(b) if b <= 10 && !fix.charging && !st.low_battery_sent => {
                    broadcast(st, &CircleMessage::LowBattery { battery_pct: b, last_fix: Some(fix) })?;
                    st.low_battery_sent = true;
                    urgent = true;
                }
                Some(b) if b > 20 || fix.charging => st.low_battery_sent = false,
                _ => {}
            }

            if st.gate.is_significant(&fix, &policy) || urgent {
                st.pending_fixes.push(fix);
            }
            Ok(urgent || (!st.pending_fixes.is_empty() && st.gate.should_flush(now, &policy, false)))
        })
    }

    pub fn check_in(&self, circle_id: String, message: String) -> Result<(), OrbitError> {
        self.mutate(|st| {
            let fix = st.my_history.last().copied();
            queue(st, &circle_id, &CircleMessage::CheckIn { message, fix })
        })
    }

    /// SOS: shares high-accuracy location with every circle until cancelled,
    /// even if sharing was paused (the user pressed the button themselves).
    pub fn start_sos(&self, note: String) -> Result<(), OrbitError> {
        self.mutate(|st| {
            st.sos = Some(note.clone());
            let fix = st.my_history.last().copied();
            broadcast(st, &CircleMessage::Sos { active: true, fix, note })
        })
    }

    pub fn cancel_sos(&self) -> Result<(), OrbitError> {
        self.mutate(|st| {
            st.sos = None;
            broadcast(st, &CircleMessage::Sos { active: false, fix: None, note: String::new() })
        })
    }

    /// Pause sharing with every circle. Circles see "paused", never a fake spot.
    pub fn pause_sharing(&self, until_ms: Option<u64>) -> Result<(), OrbitError> {
        self.mutate(|st| {
            st.sharing = SharingState::Paused { until_ms };
            st.pending_fixes.clear();
            broadcast(st, &CircleMessage::Sharing { state: st.sharing.clone() })
        })
    }

    pub fn resume_sharing(&self) -> Result<(), OrbitError> {
        self.mutate(|st| {
            st.sharing = SharingState::Sharing;
            broadcast(st, &CircleMessage::Sharing { state: SharingState::Sharing })
        })
    }

    /// Ask a member's phone to play a sound (find a lost phone).
    pub fn ring_member(&self, circle_id: String, member_id: String) -> Result<(), OrbitError> {
        self.mutate(|st| queue(st, &circle_id, &CircleMessage::Ring { target_member: member_id }))
    }

    /// "I'm looking at the map": ask a member for live updates for up to 5 min.
    /// Their app shows that someone requested live mode.
    pub fn request_live(&self, circle_id: String, member_id: String, now_ms: u64) -> Result<(), OrbitError> {
        self.mutate(|st| queue(st, &circle_id, &CircleMessage::Watching { target_member: member_id, until_ms: now_ms + 5 * 60_000 }))
    }

    pub fn my_history(&self, since_ms: u64, simplify_m: f64) -> Vec<LocationFix> {
        let st = self.state.lock().unwrap();
        let pts: Vec<_> = st.my_history.iter().filter(|f| f.timestamp_ms >= since_ms).copied().collect();
        if simplify_m > 0.0 { simplify(&pts, simplify_m) } else { pts }
    }

    pub fn member_history(&self, circle_id: String, member_id: String, since_ms: u64) -> Result<Vec<LocationFix>, OrbitError> {
        let st = self.state.lock().unwrap();
        let c = find(&st.circles, &circle_id)?;
        let m = c.members.get(&member_id).ok_or_else(|| OrbitError::NotFound("member".into()))?;
        Ok(m.history.iter().filter(|f| f.timestamp_ms >= since_ms).copied().collect())
    }

    pub fn set_history_retention_days(&self, days: u32) -> Result<(), OrbitError> {
        self.mutate(|st| {
            st.history_retention_days = days.clamp(1, 365);
            Ok(())
        })
    }

    pub fn delete_my_history(&self) -> Result<(), OrbitError> {
        self.mutate(|st| {
            st.my_history.clear();
            Ok(())
        })
    }

    /// Map tile (256px PNG) fetched through the relay over Tor and cached on
    /// disk, so map browsing never leaks your area to a tile server.
    pub fn fetch_map_tile(&self, z: u8, x: u32, y: u32) -> Result<Vec<u8>, OrbitError> {
        if z > 19 || x >= 1u32 << z || y >= 1u32 << z {
            return Err(OrbitError::Invalid("tile out of range".into()));
        }
        let path = self.dir.join("tiles").join(format!("{z}")).join(format!("{x}_{y}.png"));
        if let Ok(b) = std::fs::read(&path) {
            return Ok(b);
        }
        let bytes = self.transport.get(&format!("{}/{z}/{x}/{y}", crate::wire::TILE_PATH))?;
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
            let _ = std::fs::write(&path, &bytes);
        }
        Ok(bytes)
    }

    pub fn set_network_active(&self, active: bool) {
        self.transport.set_active(active);
    }

    /// Send everything queued and fetch everything new in one round trip.
    pub fn sync(&self, now_ms: u64) -> Result<Vec<CircleEvent>, OrbitError> {
        // 1. Build the request under the lock.
        let (req, n_out) = {
            let mut st = self.state.lock().unwrap();
            if !st.pending_fixes.is_empty() {
                let fixes = std::mem::take(&mut st.pending_fixes);
                let last = fixes.last().copied();
                broadcast(&mut st, &CircleMessage::Locations { fixes })?;
                st.gate.mark_sent(last, now_ms);
            }
            let mut fetch: Vec<(String, u64)> = st.circles.iter().map(|c| (c.key.mailbox_id(), c.cursor)).collect();
            fetch.push((st.identity.inbox_id(), st.inbox_cursor));
            let n = st.outbox.len();
            (SyncRequest { posts: st.outbox.clone(), fetch }, n)
        };
        // 2. Network, without holding the lock.
        let resp = self.transport.sync(&req)?;
        // 3. Apply.
        let events = {
            let mut st = self.state.lock().unwrap();
            let n = n_out.min(st.outbox.len());
            st.outbox.drain(..n);
            let me = st.identity.public_id();
            let inbox = st.identity.inbox_id();
            let mut events = vec![];
            let mut items = resp.items;
            items.sort_by_key(|(_, seq, _)| *seq);
            for (mb, seq, blob) in items {
                if mb == inbox {
                    st.inbox_cursor = st.inbox_cursor.max(seq);
                    if let Ok(pt) = st.identity.open_sealed(&blob) {
                        if let Ok(msg) = postcard::from_bytes::<InboxMessage>(&pt) {
                            handle_inbox(&mut st, msg, &mut events);
                        }
                    }
                    continue;
                }
                let Some(ci) = st.circles.iter().position(|c| c.key.mailbox_id() == mb) else { continue };
                st.circles[ci].cursor = st.circles[ci].cursor.max(seq);
                let Ok((sender, body)) = st.circles[ci].key.decrypt(&blob) else { continue };
                if sender == me {
                    continue;
                }
                let Ok(msg) = postcard::from_bytes::<CircleMessage>(&body) else { continue };
                handle_circle(&mut st, ci, &me, &sender, msg, now_ms, &mut events);
            }
            events
        };
        self.save()?;
        Ok(events)
    }
}

fn make_transport(relay: &str, data_dir: &str) -> Result<Arc<dyn Transport>, OrbitError> {
    if relay.starts_with("memory:") {
        return Ok(Arc::new(crate::transport::MemoryTransport::default()));
    }
    #[cfg(feature = "tor")]
    if crate::transport::split_url(relay)?.0.ends_with(".onion") {
        let state = format!("{data_dir}/tor-state");
        let cache = format!("{data_dir}/tor-cache");
        return Ok(Arc::new(crate::transport::TorTransport::new(relay, &state, &cache)?));
    }
    let _ = data_dir;
    Ok(Arc::new(crate::transport::LoopbackTransport::new(relay)?))
}

fn find<'a>(cs: &'a [CircleState], id: &str) -> Result<&'a CircleState, OrbitError> {
    cs.iter().find(|c| c.id == id).ok_or_else(|| OrbitError::NotFound("circle".into()))
}

fn find_mut<'a>(cs: &'a mut [CircleState], id: &str) -> Result<&'a mut CircleState, OrbitError> {
    cs.iter_mut().find(|c| c.id == id).ok_or_else(|| OrbitError::NotFound("circle".into()))
}

fn queue(st: &mut State, circle_id: &str, msg: &CircleMessage) -> Result<(), OrbitError> {
    let body = postcard::to_allocvec(msg).map_err(|e| OrbitError::Invalid(e.to_string()))?;
    let c = find(&st.circles, circle_id)?;
    let blob = c.key.encrypt(&st.identity, &body);
    let mb = c.key.mailbox_id();
    st.outbox.push((mb, blob));
    Ok(())
}

fn broadcast(st: &mut State, msg: &CircleMessage) -> Result<(), OrbitError> {
    let ids: Vec<String> = st.circles.iter().map(|c| c.id.clone()).collect();
    for id in ids {
        queue(st, &id, msg)?;
    }
    Ok(())
}

fn rotate_key(st: &mut State, circle_id: &str, me: &str) -> Result<(), OrbitError> {
    let c = find_mut(&mut st.circles, circle_id)?;
    let new_key = CircleKey::generate(c.key.epoch + 1);
    let recipients: Vec<[u8; 32]> = c.members.iter().filter(|(id, _)| id.as_str() != me).filter_map(|(_, m)| m.dh_public).collect();
    let rot = InboxMessage::KeyRotation { circle_id: circle_id.to_string(), epoch: new_key.epoch, key: new_key.key_bytes(), from: me.to_string() };
    let pt = postcard::to_allocvec(&rot).unwrap();
    c.key = new_key;
    c.cursor = 0;
    for dh in recipients {
        st.outbox.push((crate::crypto::inbox_id_for(&dh), seal_to(&dh, &pt)));
    }
    Ok(())
}

fn handle_inbox(st: &mut State, msg: InboxMessage, events: &mut Vec<CircleEvent>) {
    match msg {
        InboxMessage::KeyRotation { circle_id, epoch, key, from } => {
            if let Some(c) = st.circles.iter_mut().find(|c| c.id == circle_id) {
                // Only accept rotations from current members, moving forward.
                if epoch > c.key.epoch && c.members.contains_key(&from) {
                    if let Ok(k) = CircleKey::from_parts(epoch, &key) {
                        c.key = k;
                        c.cursor = 0;
                    }
                }
            }
        }
        InboxMessage::Removed { circle_id } => {
            let me = st.identity.public_id();
            st.circles.retain(|c| c.id != circle_id);
            events.push(CircleEvent::MemberLeft { circle_id, member_id: me });
        }
    }
}

fn handle_circle(st: &mut State, ci: usize, me: &str, sender: &str, msg: CircleMessage, now_ms: Millis, events: &mut Vec<CircleEvent>) {
    let c = &mut st.circles[ci];
    let cid = c.id.clone();
    let is_new = !c.members.contains_key(sender);
    if is_new && !matches!(msg, CircleMessage::Hello { .. }) {
        // Messages from unknown senders before their Hello still create the
        // member so nothing is silently dropped; the UI shows them as new.
        c.members.insert(sender.to_string(), MemberState::new("New member".into(), None));
    }
    let sid = sender.to_string();
    match msg {
        CircleMessage::Hello { display_name, dh_public } => {
            let m = c.members.entry(sid.clone()).or_insert_with(|| MemberState::new(display_name.clone(), Some(dh_public)));
            m.display_name = display_name.clone();
            m.dh_public = Some(dh_public);
            events.push(CircleEvent::MemberJoined { circle_id: cid.clone(), member_id: sid.clone(), display_name });
            // Let the newcomer learn who we are and what places exist.
            let hello = CircleMessage::Hello { display_name: st.display_name.clone(), dh_public: st.identity.dh_public() };
            let places = CircleMessage::Places { places: c.places.clone(), version: c.places_version };
            let sharing = CircleMessage::Sharing { state: st.sharing.clone() };
            let last = st.my_history.last().copied();
            if is_new {
                let _ = queue(st, &cid, &hello);
                let _ = queue(st, &cid, &places);
                let _ = queue(st, &cid, &sharing);
                if let (Some(f), SharingState::Sharing) = (last, &st.sharing) {
                    let _ = queue(st, &cid, &CircleMessage::Locations { fixes: vec![f] });
                }
            }
        }
        CircleMessage::Locations { fixes } => {
            let m = c.members.get_mut(&sid).unwrap();
            for f in &fixes {
                m.history.push(*f);
            }
            if m.history.len() > MEMBER_HISTORY_MAX {
                let cut = m.history.len() - MEMBER_HISTORY_MAX;
                m.history.drain(..cut);
            }
            if let Some(f) = fixes.into_iter().max_by_key(|f| f.timestamp_ms) {
                m.last_fix = Some(f);
                m.last_seen_ms = Some(f.timestamp_ms);
                m.battery_pct = f.battery_pct.or(m.battery_pct);
                events.push(CircleEvent::LocationUpdated { circle_id: cid, member_id: sid, fix: f });
            }
        }
        CircleMessage::PlaceEvent { place_id, entered, at_ms } => {
            let name = c.places.iter().find(|p| p.id == place_id).map(|p| p.name.clone()).unwrap_or_else(|| "a place".into());
            let m = c.members.get_mut(&sid).unwrap();
            m.at_place = if entered { Some(place_id) } else { None };
            events.push(if entered {
                CircleEvent::Arrived { circle_id: cid, member_id: sid, place_name: name, at_ms }
            } else {
                CircleEvent::Left { circle_id: cid, member_id: sid, place_name: name, at_ms }
            });
        }
        CircleMessage::CheckIn { message, fix } => {
            if let Some(f) = fix {
                c.members.get_mut(&sid).unwrap().last_fix = Some(f);
            }
            events.push(CircleEvent::CheckIn { circle_id: cid, member_id: sid, message: truncate(message, 280), fix });
        }
        CircleMessage::Sos { active, fix, note } => {
            let m = c.members.get_mut(&sid).unwrap();
            m.sos_active = active;
            if let Some(f) = fix {
                m.last_fix = Some(f);
            }
            events.push(if active { CircleEvent::Sos { circle_id: cid, member_id: sid, fix, note: truncate(note, 280) } } else { CircleEvent::SosCancelled { circle_id: cid, member_id: sid } });
        }
        CircleMessage::LowBattery { battery_pct, last_fix } => {
            let m = c.members.get_mut(&sid).unwrap();
            m.battery_pct = Some(battery_pct);
            if let Some(f) = last_fix {
                m.last_fix = Some(f);
            }
            events.push(CircleEvent::LowBattery { circle_id: cid, member_id: sid, battery_pct, last_fix });
        }
        CircleMessage::Sharing { state } => {
            c.members.get_mut(&sid).unwrap().sharing = state.clone();
            events.push(CircleEvent::SharingChanged { circle_id: cid, member_id: sid, sharing: state });
        }
        CircleMessage::Places { places, version } => {
            if version > c.places_version || (version == c.places_version && places != c.places && sid.as_str() > me) {
                c.places = places.into_iter().filter(|p| (20.0..=5_000.0).contains(&p.radius_m)).take(100).collect();
                c.places_version = version;
                events.push(CircleEvent::PlacesChanged { circle_id: cid });
            }
        }
        CircleMessage::Ring { target_member } => {
            if target_member == me {
                events.push(CircleEvent::RingRequested { circle_id: cid, from_member_id: sid });
            }
        }
        CircleMessage::Watching { target_member, until_ms } => {
            if target_member == me {
                let until = until_ms.min(now_ms + 10 * 60_000);
                c.watchers.insert(sid.clone(), until);
                events.push(CircleEvent::LiveModeRequested { circle_id: cid, from_member_id: sid, until_ms: until });
            }
        }
        CircleMessage::Leave => {
            c.members.remove(&sid);
            events.push(CircleEvent::MemberLeft { circle_id: cid.clone(), member_id: sid });
            // Whoever sorts first among the remaining members rotates the key,
            // so the leaver cannot read future messages.
            if c.members.keys().next().map(|k| k.as_str()) == Some(me) {
                let me = me.to_string();
                let _ = rotate_key(st, &cid, &me);
            }
        }
    }
}

fn summary(c: &CircleState) -> CircleSummary {
    CircleSummary {
        id: c.id.clone(),
        name: c.name.clone(),
        epoch: c.key.epoch,
        places: c.places.clone(),
        members: c
            .members
            .iter()
            .map(|(id, m)| Member {
                id: id.clone(),
                display_name: m.display_name.clone(),
                last_fix: m.last_fix,
                sharing: m.sharing.clone(),
                at_place: m.at_place.clone(),
                sos_active: m.sos_active,
                last_seen_ms: m.last_seen_ms,
                battery_pct: m.battery_pct,
            })
            .collect(),
    }
}

fn truncate(s: String, n: usize) -> String {
    s.chars().take(n).collect()
}

fn prune_history(h: &mut Vec<LocationFix>, days: u32, now: Millis) {
    let cutoff = now.saturating_sub(days as u64 * 86_400_000);
    if h.first().is_some_and(|f| f.timestamp_ms < cutoff) {
        h.retain(|f| f.timestamp_ms >= cutoff);
    }
}

fn save(path: &std::path::Path, key: &[u8; 32], st: &State) -> Result<(), OrbitError> {
    let pt = postcard::to_allocvec(st).map_err(|e| OrbitError::Storage(e.to_string()))?;
    let mut nonce = [0u8; 24];
    rand::thread_rng().fill_bytes(&mut nonce);
    let ct = XChaCha20Poly1305::new(key.into()).encrypt(XNonce::from_slice(&nonce), pt.as_slice()).map_err(|_| OrbitError::Storage("encrypt".into()))?;
    let tmp = path.with_extension("tmp");
    let mut out = nonce.to_vec();
    out.extend_from_slice(&ct);
    std::fs::write(&tmp, out)?;
    std::fs::rename(tmp, path)?;
    Ok(())
}

fn load(path: &std::path::Path, key: &[u8; 32]) -> Result<State, OrbitError> {
    let raw = std::fs::read(path)?;
    if raw.len() < 24 {
        return Err(OrbitError::Storage("state file corrupted".into()));
    }
    let pt = XChaCha20Poly1305::new(key.into())
        .decrypt(XNonce::from_slice(&raw[..24]), &raw[24..])
        .map_err(|_| OrbitError::Storage("wrong storage key or corrupted state".into()))?;
    postcard::from_bytes(&pt).map_err(|e| OrbitError::Storage(e.to_string()))
}
