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

use crate::crash::{AccelSample, CrashDetector, CrashIncident, CrashPhase, CrashTick, MemberCrash, RESPONSE_WINDOW_MS};
use crate::crypto::{hex, seal_to, CircleKey, Identity};
use crate::error::OrbitError;
use crate::geo::{simplify, GeofenceTracker, PlaceTransition};
use crate::model::*;
use crate::protocol::{CircleMessage, InboxMessage, Invite};
use crate::scheduler::{policy_for, DeviceContext, LocationPolicy, UploadGate};
use crate::transport::Transport;
use crate::wire::SyncRequest;

const STATE_FILE: &str = "orbit.state";
/// Safety cap; history is normally limited by age and thinned (see trips.rs).
const MEMBER_HISTORY_MAX: usize = 20_000;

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

/// State added after the first release. It is stored after `State` in the
/// same encrypted file, so phones with an older state file load it as empty.
#[derive(Serialize, Deserialize, Default)]
struct Ext {
    /// Crash detection is on unless turned off.
    crash_detection_off: bool,
    my_phone: Option<String>,
    /// member id -> phone number they shared.
    phones: BTreeMap<String, String>,
    my_crash: Option<CrashIncident>,
    /// "circle_id/member_id" -> their latest crash alert.
    member_crash: BTreeMap<String, MemberCrash>,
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
    #[serde(skip)]
    ext: Ext,
}

#[cfg_attr(feature = "ffi", derive(uniffi::Object))]
pub struct OrbitClient {
    state: Mutex<State>,
    transport: Arc<dyn Transport>,
    dir: PathBuf,
    storage_key: [u8; 32],
    crash: Mutex<CrashDetector>,
    /// False while the app is in the background: tile prefetch stops early.
    foreground: std::sync::atomic::AtomicBool,
    tiles: crate::tiles::TileBatcher,
    /// Bumped on every map move: an older look-ahead stops early.
    view_gen: std::sync::atomic::AtomicU64,
    /// Anti-spam for "Ring" and "Live": when this phone last sent one to each
    /// member, and when it last let one from each member through.
    sent_at: Mutex<std::collections::HashMap<String, Millis>>,
    heard_at: Mutex<std::collections::HashMap<String, Millis>>,
}

/// A member can be rung once per 30 s, and asked for live location once per minute.
const RING_EVERY_MS: Millis = 30_000;
const LIVE_EVERY_MS: Millis = 60_000;
/// However many friends ring, this phone rings at most once per 10 s.
const ANY_RING_EVERY_MS: Millis = 10_000;

/// Constructors usable only from Rust (tests, CLI, the relay demo).
impl OrbitClient {
    fn store_tile(&self, z: u8, x: u32, y: u32, bytes: &[u8]) {
        let path = self.tile_path(z, x, y);
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
            // Write then rename, so the map never reads half a tile.
            let tmp = path.with_extension("part");
            if std::fs::write(&tmp, bytes).is_ok() {
                let _ = std::fs::rename(&tmp, &path);
            }
        }
    }

    /// None (and the time is recorded) if `key` may go now, else seconds to wait.
    fn cooldown(&self, key: &str, now_ms: Millis, every_ms: Millis) -> Option<u32> {
        let mut sent = self.sent_at.lock().unwrap();
        match sent.get(key) {
            Some(&t) if now_ms < t + every_ms && now_ms >= t => Some(((t + every_ms - now_ms) / 1000).max(1) as u32),
            _ => {
                sent.insert(key.to_string(), now_ms);
                None
            }
        }
    }

    /// Drop ring and live-view requests that come too often, so a friend
    /// pressing the button again and again (or a backlog after being offline)
    /// rings this phone once, not twenty times.
    fn throttle_events(&self, events: Vec<CircleEvent>, now_ms: Millis) -> Vec<CircleEvent> {
        let mut heard = self.heard_at.lock().unwrap();
        let mut ok = |key: String, every: Millis| match heard.get(&key) {
            Some(&t) if now_ms < t + every && now_ms >= t => false,
            _ => {
                heard.insert(key, now_ms);
                true
            }
        };
        events
            .into_iter()
            .filter(|e| match e {
                CircleEvent::RingRequested { circle_id, from_member_id } => {
                    let from = ok(format!("ring/{circle_id}/{from_member_id}"), RING_EVERY_MS);
                    from && ok("ring/any".into(), ANY_RING_EVERY_MS)
                }
                CircleEvent::LiveModeRequested { circle_id, from_member_id, .. } => ok(format!("live/{circle_id}/{from_member_id}"), LIVE_EVERY_MS),
                _ => true,
            })
            .collect()
    }

    fn is_foreground(&self) -> bool {
        self.foreground.load(std::sync::atomic::Ordering::Relaxed)
    }

    fn tile_path(&self, z: u8, x: u32, y: u32) -> std::path::PathBuf {
        self.dir.join("tiles").join(format!("{z}")).join(format!("{x}_{y}.png"))
    }

    /// Keep the on-phone tile cache bounded: when full, drop the half used least recently.
    fn trim_tile_cache(&self, max_files: usize) {
        let mut files = vec![];
        if let Ok(zs) = std::fs::read_dir(self.dir.join("tiles")) {
            for z in zs.flatten() {
                if let Ok(fs) = std::fs::read_dir(z.path()) {
                    for f in fs.flatten() {
                        let t = f.metadata().and_then(|m| m.modified()).ok();
                        files.push((t, f.path()));
                    }
                }
            }
        }
        if files.len() <= max_files {
            return;
        }
        files.sort();
        for (_, p) in files.iter().take(files.len() / 2) {
            let _ = std::fs::remove_file(p);
        }
    }

    pub fn with_transport(data_dir: &str, storage_key: &[u8], display_name: &str, transport: Arc<dyn Transport>, relay: &str) -> Result<Arc<Self>, OrbitError> {
        let storage_key: [u8; 32] = storage_key.try_into().map_err(|_| OrbitError::Invalid("storage key must be 32 bytes".into()))?;
        let dir = PathBuf::from(data_dir);
        std::fs::create_dir_all(&dir)?;
        let path = dir.join(STATE_FILE);
        let state = if path.exists() {
            let mut st = load(&path, &storage_key)?;
            if !relay.is_empty() && st.relay != relay {
                // Moved to another relay: its mailboxes start empty, so read
                // from the beginning and hand out invites for the new one.
                st.relay = relay.to_string();
                st.inbox_cursor = 0;
                for c in st.circles.iter_mut() {
                    c.cursor = 0;
                }
            }
            st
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
                ext: Ext::default(),
            }
        };
        let c = Arc::new(Self { state: Mutex::new(state), transport, dir, storage_key, crash: Mutex::new(CrashDetector::default()), foreground: std::sync::atomic::AtomicBool::new(true), tiles: Default::default(), view_gen: Default::default(), sent_at: Default::default(), heard_at: Default::default() });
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
            members.insert(me, own_member(st));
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
            members.insert(st.identity.public_id(), own_member(st));
            st.circles.push(CircleState { id: inv.circle_id.clone(), name: inv.circle_name, key, cursor: 0, members, places: vec![], places_version: 0, my_geofence: Default::default(), watchers: Default::default() });
            let hello = CircleMessage::Hello { display_name: st.display_name.clone(), dh_public: st.identity.dh_public() };
            queue(st, &inv.circle_id, &hello)?;
            let sharing = CircleMessage::Sharing { state: st.sharing.clone() };
            queue(st, &inv.circle_id, &sharing)?;
            if let Some(p) = st.ext.my_phone.clone() {
                queue(st, &inv.circle_id, &CircleMessage::Profile { phone: Some(p) })?;
            }
            // Show up on the map right away, not only after the next GPS fix.
            if let (Some(f), SharingState::Sharing) = (st.my_history.last().copied(), &st.sharing) {
                queue(st, &inv.circle_id, &CircleMessage::Locations { fixes: vec![f] })?;
            }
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
        st.circles.iter().map(|c| summary(c, &st.ext)).collect()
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
        ctx.sos_active |= st.sos.is_some() || st.ext.my_crash.is_some() || self.crash.lock().unwrap().checking();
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
        self.crash.lock().unwrap().on_fix(&fix);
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
            if st.my_history.len() % 50 == 0 {
                crate::trips::compact(&mut st.my_history, now);
            }

            // A crash alert shares location even while paused, like SOS.
            let sharing = matches!(st.sharing, SharingState::Sharing) || st.sos.is_some() || st.ext.my_crash.is_some();
            if !sharing {
                return Ok(false);
            }
            let mut urgent = st.sos.is_some() || st.ext.my_crash.is_some();
            // Show yourself on your own map and member list.
            let me = st.identity.public_id();
            for c in st.circles.iter_mut() {
                if let Some(m) = c.members.get_mut(&me) {
                    m.last_fix = Some(fix);
                    m.last_seen_ms = Some(now);
                    m.battery_pct = fix.battery_pct.or(m.battery_pct);
                }
            }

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
    /// Returns 0 when the ring was queued, or how many seconds to wait: a
    /// member can be rung once per 30 s, however often the button is pressed.
    pub fn ring_member(&self, circle_id: String, member_id: String, now_ms: u64) -> Result<u32, OrbitError> {
        if let Some(wait) = self.cooldown(&format!("ring/{circle_id}/{member_id}"), now_ms, RING_EVERY_MS) {
            return Ok(wait);
        }
        self.mutate(|st| queue(st, &circle_id, &CircleMessage::Ring { target_member: member_id }))?;
        Ok(0)
    }

    /// "I'm looking at the map": ask a member for live updates for up to 5 min.
    /// Their app shows that someone requested live mode. Returns 0 when sent,
    /// or the seconds to wait (once per minute per member).
    pub fn request_live(&self, circle_id: String, member_id: String, now_ms: u64) -> Result<u32, OrbitError> {
        if let Some(wait) = self.cooldown(&format!("live/{circle_id}/{member_id}"), now_ms, LIVE_EVERY_MS) {
            return Ok(wait);
        }
        self.mutate(|st| queue(st, &circle_id, &CircleMessage::Watching { target_member: member_id, until_ms: now_ms + 5 * 60_000 }))?;
        Ok(0)
    }

    // ------------------------------------------------------------ crash alerts

    pub fn crash_detection_enabled(&self) -> bool {
        !self.state.lock().unwrap().ext.crash_detection_off
    }

    pub fn set_crash_detection(&self, enabled: bool) -> Result<(), OrbitError> {
        self.mutate(|st| {
            st.ext.crash_detection_off = !enabled;
            Ok(())
        })
    }

    /// Should the app run the accelerometer now? Only shortly after the phone
    /// moved at driving speed, so it costs nothing the rest of the time.
    pub fn crash_sensing_wanted(&self, now_ms: u64) -> bool {
        self.crash_detection_enabled() && self.crash.lock().unwrap().sensing_wanted(now_ms)
    }

    /// Feed batched accelerometer readings while sensing is wanted.
    pub fn on_acceleration(&self, samples: Vec<AccelSample>, now_ms: u64) -> Result<CrashTick, OrbitError> {
        if !self.crash_detection_enabled() {
            return Ok(CrashTick::Idle);
        }
        let det = self.crash.lock().unwrap().on_samples(&samples, now_ms);
        match det {
            Some(d) => self.begin_crash(d.peak_g, now_ms, false),
            None => self.crash_tick(now_ms),
        }
    }

    /// Call about once a second while `crash_incident()` or an impact check is
    /// pending. Escalates when the response window runs out.
    pub fn crash_tick(&self, now_ms: u64) -> Result<CrashTick, OrbitError> {
        if let Some(d) = self.crash.lock().unwrap().check(now_ms) {
            if self.crash_detection_enabled() {
                return self.begin_crash(d.peak_g, now_ms, false);
            }
        }
        let due = {
            let st = self.state.lock().unwrap();
            st.ext.my_crash.filter(|i| !i.escalated && now_ms >= i.respond_by_ms)
        };
        match due {
            Some(_) => self.crash_need_help(),
            None => Ok(CrashTick::Idle),
        }
    }

    /// The crash alert on this phone, if one is open.
    pub fn crash_incident(&self) -> Option<CrashIncident> {
        self.state.lock().unwrap().ext.my_crash
    }

    /// Runs the whole crash-alert flow on purpose, clearly marked as a test
    /// for the circle, so people can try it without being in a crash.
    pub fn start_test_crash(&self, now_ms: u64) -> Result<CrashTick, OrbitError> {
        self.begin_crash(0.0, now_ms, true)
    }

    /// "I'm OK": tells the circle and closes the alert.
    pub fn crash_im_ok(&self) -> Result<(), OrbitError> {
        self.mutate(|st| {
            let Some(i) = st.ext.my_crash.take() else { return Ok(()) };
            if i.escalated && st.sos.as_deref() == Some(CRASH_SOS_NOTE) {
                st.sos = None;
                broadcast(st, &CircleMessage::Sos { active: false, fix: None, note: String::new() })?;
            }
            broadcast(st, &CircleMessage::Crash { phase: CrashPhase::Okay, fix: None, detected_ms: i.detected_ms, respond_by_ms: i.respond_by_ms, test: i.test })
        })
    }

    /// "Get help" pressed, or no answer in time: tell the circle they need help
    /// and switch to SOS live location. The app then opens the emergency dialer.
    pub fn crash_need_help(&self) -> Result<CrashTick, OrbitError> {
        self.mutate(|st| {
            let Some(mut i) = st.ext.my_crash else { return Ok(CrashTick::Idle) };
            if i.escalated {
                return Ok(CrashTick::Idle);
            }
            i.escalated = true;
            st.ext.my_crash = Some(i);
            let fix = st.my_history.last().copied();
            broadcast(st, &CircleMessage::Crash { phase: CrashPhase::NeedsHelp, fix, detected_ms: i.detected_ms, respond_by_ms: i.respond_by_ms, test: i.test })?;
            if !i.test && st.sos.is_none() {
                st.sos = Some(CRASH_SOS_NOTE.to_string());
                broadcast(st, &CircleMessage::Sos { active: true, fix, note: CRASH_SOS_NOTE.to_string() })?;
            }
            Ok(CrashTick::Escalated { incident: i })
        })
    }

    fn begin_crash(&self, peak_g: f32, now_ms: u64, test: bool) -> Result<CrashTick, OrbitError> {
        self.mutate(|st| {
            if st.ext.my_crash.is_some() {
                return Ok(CrashTick::Idle);
            }
            let i = CrashIncident { detected_ms: now_ms, respond_by_ms: now_ms + RESPONSE_WINDOW_MS, peak_g, test, escalated: false };
            st.ext.my_crash = Some(i);
            let fix = st.my_history.last().copied();
            broadcast(st, &CircleMessage::Crash { phase: CrashPhase::Checking, fix, detected_ms: i.detected_ms, respond_by_ms: i.respond_by_ms, test })?;
            Ok(CrashTick::Detected { incident: i })
        })
    }

    /// Share a phone number with your circles so they can call or text you
    /// (for example after a crash alert). Empty or None removes it.
    pub fn set_my_phone(&self, phone: Option<String>) -> Result<(), OrbitError> {
        let phone = match phone.map(|p| p.trim().to_string()).filter(|p| !p.is_empty()) {
            None => None,
            Some(p) => Some(clean_phone(&p).ok_or_else(|| OrbitError::Invalid("That doesn't look like a phone number".into()))?),
        };
        self.mutate(|st| {
            st.ext.my_phone = phone.clone();
            broadcast(st, &CircleMessage::Profile { phone })
        })
    }

    /// Street address for a spot, looked up through the relay over Tor and
    /// cached on the phone. Coordinates are rounded to about 10 m first.
    pub fn reverse_geocode(&self, lat: f64, lon: f64) -> Result<String, OrbitError> {
        if !(-90.0..=90.0).contains(&lat) || !(-180.0..=180.0).contains(&lon) {
            return Err(OrbitError::Invalid("coordinates out of range".into()));
        }
        let (la, lo) = (format!("{lat:.4}"), format!("{lon:.4}"));
        let path = self.dir.join("geocode").join(format!("{la}_{lo}.txt"));
        if let Ok(s) = std::fs::read_to_string(&path) {
            return Ok(s);
        }
        let bytes = self.transport.get(&format!("{}/{la}/{lo}", crate::wire::GEOCODE_PATH))?;
        let text = String::from_utf8_lossy(&bytes).chars().filter(|c| !c.is_control()).take(300).collect::<String>().trim().to_string();
        if text.is_empty() {
            return Err(OrbitError::NotFound("address".into()));
        }
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
            let _ = std::fs::write(&path, &text);
        }
        Ok(text)
    }

    /// Ready-to-send text for emergency services (or anyone) about a member
    /// in a crash alert: what happened, how long they've been unresponsive,
    /// exact coordinates with a map link, and the street address if known.
    pub fn emergency_message(&self, circle_id: String, member_id: String, now_ms: u64, address: Option<String>) -> Result<String, OrbitError> {
        let st = self.state.lock().unwrap();
        let c = find(&st.circles, &circle_id)?;
        let m = c.members.get(&member_id).ok_or_else(|| OrbitError::NotFound("member".into()))?;
        let crash = st.ext.member_crash.get(&format!("{circle_id}/{member_id}")).copied();
        let mut out = String::new();
        match crash {
            Some(k) if k.phase != CrashPhase::Okay => {
                out.push_str(&format!("EMERGENCY: possible car crash. {} may be hurt", m.display_name));
                if !k.test {
                    let secs = now_ms.saturating_sub(k.detected_ms) / 1000;
                    out.push_str(&format!(" and has not responded for {} min {} s", secs / 60, secs % 60));
                }
                out.push('.');
                if k.test {
                    out.push_str(" (THIS IS A TEST)");
                }
            }
            _ => out.push_str(&format!("EMERGENCY: {} needs help.", m.display_name)),
        }
        match m.last_fix {
            Some(f) => {
                let age = now_ms.saturating_sub(f.timestamp_ms) / 1000;
                let when = if age < 90 { format!("{age} s ago") } else { format!("{} min ago", age / 60) };
                out.push_str(&format!(
                    "\nLocation: {:.5}, {:.5} (within {} m, {when})\nMap: https://www.openstreetmap.org/?mlat={:.5}&mlon={:.5}#map=18/{:.5}/{:.5}",
                    f.lat, f.lon, f.accuracy_m.round() as i64, f.lat, f.lon, f.lat, f.lon
                ));
            }
            None => out.push_str("\nLocation: not available yet."),
        }
        if let Some(a) = address.map(|a| a.trim().to_string()).filter(|a| !a.is_empty()) {
            out.push_str(&format!("\nNear: {a}"));
        }
        if let Some(p) = st.ext.phones.get(&member_id) {
            out.push_str(&format!("\nTheir phone: {p}"));
        }
        out.push_str("\nSent from Orbit by a friend of theirs.");
        Ok(out)
    }

    pub fn my_phone(&self) -> Option<String> {
        self.state.lock().unwrap().ext.my_phone.clone()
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

    /// Trips over the past week, newest first. For yourself they come from
    /// this phone's own history; for others from the encrypted location
    /// updates this phone received. Nothing extra is stored on the relay.
    pub fn trips(&self, circle_id: String, member_id: String, now_ms: u64) -> Result<Vec<crate::trips::Trip>, OrbitError> {
        let st = self.state.lock().unwrap();
        let since = now_ms.saturating_sub(crate::trips::TRIP_DAYS * 86_400_000);
        if member_id == st.identity.public_id() {
            return Ok(crate::trips::trips(&st.my_history, since, now_ms));
        }
        let c = find(&st.circles, &circle_id)?;
        let m = c.members.get(&member_id).ok_or_else(|| OrbitError::NotFound("member".into()))?;
        Ok(crate::trips::trips(&m.history, since, now_ms))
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
        let path = self.tile_path(z, x, y);
        if let Ok(b) = std::fs::read(&path) {
            touch(&path);
            return Ok(b);
        }
        let bytes = self.tiles.fetch(self.transport.as_ref(), tile_url(z, x, y))?;
        self.store_tile(z, x, y, &bytes);
        Ok(bytes)
    }

    /// Tile-loading counters since the last call (map speed test only).
    pub fn tile_stats(&self) -> String {
        crate::transport::stats::take()
    }

    /// A tile from the phone's cache only, never the network. The map uses it
    /// to show a blurry zoomed-up parent tile at once while the sharp one loads,
    /// and when there is no connection.
    pub fn cached_map_tile(&self, z: u8, x: u32, y: u32) -> Option<Vec<u8>> {
        if z > 19 || x >= 1u32 << z || y >= 1u32 << z {
            return None;
        }
        let path = self.tile_path(z, x, y);
        let b = std::fs::read(&path).ok()?;
        touch(&path);
        Some(b)
    }

    /// The map stopped moving: load what the next pan or zoom will need, so it
    /// comes from the phone instead of the network. One tile beyond each edge
    /// of the screen, the level above (zoom out), and the middle of the level
    /// below (zoom in). At most about 100 small tiles, only while the app is on
    /// screen, and abandoned as soon as the map moves again.
    pub fn prefetch_view(&self, zoom: u8, north: f64, south: f64, east: f64, west: f64) {
        use std::sync::atomic::Ordering;
        let gen = self.view_gen.fetch_add(1, Ordering::SeqCst) + 1;
        let zoom = zoom.min(19);
        let mut want: Vec<(u8, u32, u32)> = vec![];
        let mut add = |z: u8, x0: i64, y0: i64, x1: i64, y1: i64| {
            let n = 1i64 << z;
            for y in y0.max(0)..=y1.min(n - 1) {
                for x in x0.max(0)..=x1.min(n - 1) {
                    if !want.contains(&(z, x as u32, y as u32)) {
                        want.push((z, x as u32, y as u32));
                    }
                }
            }
        };
        let rect = |z: u8| {
            let (x0, y0) = crate::geo::tile_xy(north, west, z);
            let (x1, y1) = crate::geo::tile_xy(south, east, z);
            (x0 as i64, y0 as i64, x1 as i64, y1 as i64)
        };
        let (x0, y0, x1, y1) = rect(zoom);
        if (x1 - x0 + 1) * (y1 - y0 + 1) > 80 {
            return; // a huge or odd view: nothing sensible to preload
        }
        add(zoom, x0 - 1, y0 - 1, x1 + 1, y1 + 1);
        if zoom > 0 {
            let (a, b, c, d) = rect(zoom - 1);
            add(zoom - 1, a - 1, b - 1, c + 1, d + 1);
        }
        if zoom < 19 {
            let (a, b, c, d) = rect(zoom + 1);
            let (qw, qh) = ((c - a) / 4, (d - b) / 4);
            add(zoom + 1, a + qw, b + qh, c - qw, d - qh);
        }
        want.truncate(120);
        let todo: Vec<_> = want.into_iter().filter(|(z, x, y)| !self.tile_path(*z, *x, *y).exists()).collect();
        if todo.is_empty() {
            return;
        }
        // Tiles on screen first: start once the map has what it needs.
        self.tiles.wait_until_idle(std::time::Duration::from_secs(20));
        if self.view_gen.load(std::sync::atomic::Ordering::SeqCst) != gen {
            return; // the map moved meanwhile; a newer look-ahead takes over
        }
        // Two streams, small batches, checking between batches whether the map
        // has moved on. Tiles the screen asks for meanwhile use the other streams.
        let next = std::sync::Mutex::new(todo.chunks(12).collect::<Vec<_>>().into_iter());
        std::thread::scope(|s| {
            for _ in 0..2 {
                s.spawn(|| loop {
                    if self.view_gen.load(Ordering::SeqCst) != gen || !self.is_foreground() {
                        return;
                    }
                    let Some(chunk) = next.lock().unwrap().next() else { return };
                    let paths: Vec<String> = chunk.iter().map(|(z, x, y)| tile_url(*z, *x, *y)).collect();
                    let results = self.transport.get_many(&paths);
                    if results.iter().all(|r| r.is_err()) {
                        return; // relay unreachable: try again on the next move
                    }
                    for ((z, x, y), r) in chunk.iter().zip(results) {
                        if let Ok(bytes) = r {
                            self.store_tile(*z, *x, *y, &bytes);
                        }
                    }
                });
            }
        });
    }

    /// Warm the tile cache around a point, so the map opens instantly: a
    /// 5x5 block at `zoom` and 3x3 blocks at the two levels above (about 43
    /// tiles, under 1 MB, fetched once and then kept on the phone). Tiles go
    /// out pipelined over a few Tor streams instead of one stream each.
    /// Also trims the cache.
    pub fn prefetch_tiles(&self, lat: f64, lon: f64, zoom: u8) {
        let mut want = vec![];
        for (z, r) in [(zoom, 2i64), (zoom.saturating_sub(1), 1), (zoom.saturating_sub(2), 1)] {
            let (cx, cy) = crate::geo::tile_xy(lat, lon, z);
            let n = 1i64 << z;
            for dy in -r..=r {
                for dx in -r..=r {
                    let (x, y) = (cx as i64 + dx, cy as i64 + dy);
                    if x >= 0 && y >= 0 && x < n && y < n {
                        want.push((z, x as u32, y as u32));
                    }
                }
            }
        }
        let todo: Vec<_> = want.into_iter().filter(|(z, x, y)| !self.tile_path(*z, *x, *y).exists()).collect();
        if !todo.is_empty() {
            // Tiles on screen first: a cold start shares the new Tor circuit
            // with nothing else until the map is drawn.
            std::thread::sleep(std::time::Duration::from_millis(300));
            self.tiles.wait_until_idle(std::time::Duration::from_secs(20));
            // Up to 4 streams in parallel, each carrying a share of the tiles.
            std::thread::scope(|s| {
                for chunk in todo.chunks(todo.len().div_ceil(4)) {
                    s.spawn(move || {
                        let paths: Vec<String> = chunk.iter().map(|(z, x, y)| tile_url(*z, *x, *y)).collect();
                        let results = self.transport.get_many(&paths);
                        // Relay unreachable (every tile failed): give up until the
                        // next open instead of retrying each tile alone, which
                        // could keep the radio busy for minutes.
                        let reachable = results.iter().any(|r| r.is_ok());
                        for ((z, x, y), r) in chunk.iter().zip(results) {
                            match r {
                                Ok(bytes) => self.store_tile(*z, *x, *y, &bytes),
                                Err(_) if reachable && self.is_foreground() => {
                                    let _ = self.fetch_map_tile(*z, *x, *y); // retry alone
                                }
                                Err(_) => {}
                            }
                        }
                    });
                }
            });
        }
        self.trim_tile_cache(TILE_CACHE_MAX_FILES);
    }

    /// Android: the published test build, if it is newer than `current`
    /// (the installed versionCode). Asked over Tor.
    pub fn check_update(&self, current: u64) -> Result<Option<crate::updates::UpdateInfo>, OrbitError> {
        crate::updates::check(&*self.transport, current)
    }

    /// Download an update to `path` over Tor and verify its checksum. Progress
    /// is the size of `path` + ".part". Takes a minute or so; blocks.
    pub fn download_update(&self, info: crate::updates::UpdateInfo, path: String) -> Result<(), OrbitError> {
        crate::updates::download(&*self.transport, &info, &path)
    }

    /// Port of a local proxy (127.0.0.1) that sends HTTPS through Tor. The
    /// offline map engine downloads its maps through it, so map servers never
    /// see the phone's IP address and DNS lookups stay inside Tor.
    pub fn map_proxy_port(&self) -> Result<u16, OrbitError> {
        self.transport.map_proxy()
    }

    pub fn set_network_active(&self, active: bool) {
        self.foreground.store(active, std::sync::atomic::Ordering::Relaxed);
        self.transport.set_active(active);
    }

    /// Messages waiting to go out (e.g. a crash alert queued with no signal).
    /// The app syncs as soon as the OS reports connectivity when this is > 0.
    pub fn pending_outgoing(&self) -> u32 {
        let st = self.state.lock().unwrap();
        (st.outbox.len() + usize::from(!st.pending_fixes.is_empty())) as u32
    }

    /// Send everything queued and fetch everything new. Store-and-send: if
    /// there's no connection, nothing is lost; alerts and the location trail
    /// stay queued on the phone (encrypted) and go out on the next sync.
    /// A long backlog is sent in several round trips that fit relay limits.
    pub fn sync(&self, now_ms: u64) -> Result<Vec<CircleEvent>, OrbitError> {
        let mut events = self.sync_once(now_ms)?;
        for _ in 0..8 {
            if self.state.lock().unwrap().outbox.is_empty() {
                break;
            }
            events.extend(self.sync_once(now_ms)?);
        }
        Ok(self.throttle_events(events, now_ms))
    }

    fn sync_once(&self, now_ms: u64) -> Result<Vec<CircleEvent>, OrbitError> {
        // 1. Build the request under the lock.
        let (req, n_out) = {
            let mut st = self.state.lock().unwrap();
            if !st.pending_fixes.is_empty() {
                let fixes = std::mem::take(&mut st.pending_fixes);
                let last = fixes.last().copied();
                // Chunked so a long offline trail stays under the relay's blob limit.
                for chunk in fixes.chunks(300) {
                    broadcast(&mut st, &CircleMessage::Locations { fixes: chunk.to_vec() })?;
                }
                st.gate.mark_sent(last, now_ms);
            }
            let mut fetch: Vec<(String, u64)> = st.circles.iter().map(|c| (c.key.mailbox_id(), c.cursor)).collect();
            fetch.push((st.identity.inbox_id(), st.inbox_cursor));
            // Oldest first, within the relay's per-request limits.
            let mut n = 0;
            let mut bytes = 0;
            for (_, blob) in &st.outbox {
                if n >= 200 || bytes + blob.len() > 900 * 1024 {
                    break;
                }
                n += 1;
                bytes += blob.len() + 64;
            }
            (SyncRequest { posts: st.outbox[..n].to_vec(), fetch }, n)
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
            let profile = st.ext.my_phone.clone().map(|p| CircleMessage::Profile { phone: Some(p) });
            if is_new {
                let _ = queue(st, &cid, &hello);
                if let Some(p) = &profile {
                    let _ = queue(st, &cid, p);
                }
                let _ = queue(st, &cid, &places);
                let _ = queue(st, &cid, &sharing);
                if let (Some(f), SharingState::Sharing) = (last, &st.sharing) {
                    let _ = queue(st, &cid, &CircleMessage::Locations { fixes: vec![f] });
                }
            }
        }
        CircleMessage::Locations { fixes } => {
            let m = c.members.get_mut(&sid).unwrap();
            let before = m.history.len();
            for f in &fixes {
                // Late (store-and-send) batches can arrive out of order.
                let at = m.history.partition_point(|h| h.timestamp_ms <= f.timestamp_ms);
                m.history.insert(at, *f);
            }
            prune_history(&mut m.history, crate::trips::TRIP_DAYS as u32, now_ms);
            if m.history.len() / 50 != before / 50 {
                crate::trips::compact(&mut m.history, now_ms);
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
        CircleMessage::Profile { phone } => {
            match phone.as_deref().and_then(clean_phone) {
                Some(p) => st.ext.phones.insert(sid, p),
                None => st.ext.phones.remove(&sid),
            };
        }
        CircleMessage::Crash { phase, fix, detected_ms, respond_by_ms, test } => {
            let m = c.members.get_mut(&sid).unwrap();
            if let Some(f) = fix {
                m.last_fix = Some(f);
            }
            // Trust the sender's clock only within reason.
            // Alerts may arrive late (sent when signal came back): keep the
            // original crash time so the timer is right, within a day.
            let detected_ms = if detected_ms <= now_ms + 60_000 && detected_ms + 86_400_000 >= now_ms { detected_ms } else { now_ms };
            let respond_by_ms = respond_by_ms.clamp(detected_ms, detected_ms + 10 * 60_000);
            st.ext.member_crash.insert(format!("{cid}/{sid}"), MemberCrash { phase, detected_ms, since_ms: now_ms, respond_by_ms, test });
            events.push(match phase {
                CrashPhase::Checking => CircleEvent::CrashDetected { circle_id: cid, member_id: sid, fix, detected_ms, respond_by_ms, test },
                CrashPhase::Okay => CircleEvent::CrashOkay { circle_id: cid, member_id: sid, test },
                CrashPhase::NeedsHelp => CircleEvent::CrashNeedsHelp { circle_id: cid, member_id: sid, fix, detected_ms, test },
            });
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

fn summary(c: &CircleState, ext: &Ext) -> CircleSummary {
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
                phone: ext.phones.get(id).cloned(),
                // Old alerts fade after a day.
                crash: ext.member_crash.get(&format!("{}/{}", c.id, id)).copied().filter(|k| m.last_seen_ms.map_or(true, |s| s <= k.since_ms + 86_400_000)),
            })
            .collect(),
    }
}

const CRASH_SOS_NOTE: &str = "Possible car crash: no response";

/// Keep digits and a leading +; accept common separators. 5–17 digits.
fn clean_phone(p: &str) -> Option<String> {
    let p = p.trim();
    if !p.chars().all(|c| c.is_ascii_digit() || " +-().".contains(c)) {
        return None;
    }
    let digits: String = p.chars().filter(|c| c.is_ascii_digit()).collect();
    if !(5..=17).contains(&digits.len()) {
        return None;
    }
    Some(if p.starts_with('+') { format!("+{digits}") } else { digits })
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
    let mut pt = postcard::to_allocvec(st).map_err(|e| OrbitError::Storage(e.to_string()))?;
    pt.extend(postcard::to_allocvec(&st.ext).map_err(|e| OrbitError::Storage(e.to_string()))?);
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
    let (mut st, rest): (State, &[u8]) = postcard::take_from_bytes(&pt).map_err(|e| OrbitError::Storage(e.to_string()))?;
    // Files from before `Ext` existed simply end here.
    st.ext = if rest.is_empty() { Ext::default() } else { postcard::from_bytes(rest).unwrap_or_default() };
    Ok(st)
}

/// Ask for WebP: the relay re-encodes OSM's PNGs at about half the size (an
/// older relay ignores the flag and sends PNG; both decode the same way).
fn tile_url(z: u8, x: u32, y: u32) -> String {
    format!("{}/{z}/{x}/{y}?f=webp", crate::wire::TILE_PATH)
}

/// About 8000 tiles (roughly 200 MB): the places you go stay on the phone.
const TILE_CACHE_MAX_FILES: usize = 8000;

/// Mark a tile as just used, so trimming the cache drops the least recently
/// used tiles (places you haven't looked at in a while), never your home area.
/// At most once a day per tile, so drawing the map doesn't keep writing.
fn touch(path: &std::path::Path) {
    if let Ok(f) = std::fs::File::options().write(true).open(path) {
        let old = f.metadata().and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok());
        if old.is_none_or(|d| d > std::time::Duration::from_secs(86_400)) {
            let _ = f.set_modified(std::time::SystemTime::now());
        }
    }
}

/// Your own entry in a new circle, already showing your last known position.
fn own_member(st: &State) -> MemberState {
    let mut m = MemberState::new(st.display_name.clone(), Some(st.identity.dh_public()));
    if let Some(f) = st.my_history.last().copied() {
        m.last_fix = Some(f);
        m.last_seen_ms = Some(f.timestamp_ms);
        m.battery_pct = f.battery_pct;
    }
    m
}
