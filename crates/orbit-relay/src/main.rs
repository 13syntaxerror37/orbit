//! orbit-relay: a blind mailbox server.
//!
//! It stores opaque, padded ciphertext under random mailbox ids and hands it
//! back. It never sees keys, names, member lists, IP addresses (it is reached
//! through a Tor onion service and should listen on 127.0.0.1 only) or
//! locations. Messages expire after a TTL.
//!
//! It can also proxy map tiles (`--tiles https://tile.example.org/{z}/{x}/{y}.png`)
//! so phones fetch maps through Tor as well. Use a tile provider whose usage
//! policy allows this (or self-host one); the shared cache keeps load low.
//!
//! It can also turn coordinates into a street address for crash alerts
//! (`--geocode 'https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat={lat}&lon={lon}&zoom=18'`).
//! The geocoder sees a rounded spot from the relay's IP, never who asked.
//! Lookups are cached and rate-limited to one per second (Nominatim's policy).
//!
//! Usage: orbit-relay [--listen 127.0.0.1:8080] [--ttl-hours 168] [--persist relay.db] [--tiles URL] [--geocode URL]

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Bytes;
use axum::extract::{DefaultBodyLimit, Path, State};
use axum::http::StatusCode;
use axum::routing::{get, post};
use axum::Router;
use orbit_core::wire::{valid_mailbox, SyncRequest, SyncResponse, MAX_BLOB, MAX_REQUEST, GEOCODE_PATH, SYNC_PATH, TILE_PATH};
use serde::{Deserialize, Serialize};
use tokio::sync::Mutex;

const MAX_PER_MAILBOX: usize = 5_000;
const MAX_FETCH_MAILBOXES: usize = 64;
const MAX_POSTS: usize = 256;
const MAX_RESPONSE_BYTES: usize = 4 * 1024 * 1024;

#[derive(Default, Serialize, Deserialize)]
struct Store {
    boxes: HashMap<String, Mailbox>,
}

#[derive(Default, Serialize, Deserialize)]
struct Mailbox {
    next_seq: u64,
    items: Vec<(u64, u64, Vec<u8>)>, // (seq, stored_at_s, blob)
}

impl Store {
    fn apply(&mut self, req: SyncRequest, now_s: u64) -> Result<SyncResponse, StatusCode> {
        if req.posts.len() > MAX_POSTS || req.fetch.len() > MAX_FETCH_MAILBOXES {
            return Err(StatusCode::PAYLOAD_TOO_LARGE);
        }
        if req.posts.iter().any(|(m, b)| !valid_mailbox(m) || b.len() > MAX_BLOB) || req.fetch.iter().any(|(m, _)| !valid_mailbox(m)) {
            return Err(StatusCode::BAD_REQUEST);
        }
        for (mb, blob) in req.posts {
            let b = self.boxes.entry(mb).or_default();
            b.next_seq += 1;
            b.items.push((b.next_seq, now_s, blob));
            if b.items.len() > MAX_PER_MAILBOX {
                let cut = b.items.len() - MAX_PER_MAILBOX;
                b.items.drain(..cut);
            }
        }
        let mut items = vec![];
        let mut size = 0;
        'outer: for (mb, after) in req.fetch {
            if let Some(b) = self.boxes.get(&mb) {
                for (seq, _, blob) in b.items.iter().filter(|(s, _, _)| *s > after) {
                    size += blob.len();
                    if size > MAX_RESPONSE_BYTES {
                        break 'outer; // client fetches the rest next sync
                    }
                    items.push((mb.clone(), *seq, blob.clone()));
                }
            }
        }
        Ok(SyncResponse { items })
    }

    fn expire(&mut self, now_s: u64, ttl_s: u64) {
        for b in self.boxes.values_mut() {
            b.items.retain(|(_, t, _)| now_s.saturating_sub(*t) < ttl_s);
        }
        self.boxes.retain(|_, b| !b.items.is_empty());
    }
}

struct App {
    store: Mutex<Store>,
    tiles: Option<TileProxy>,
    geocode: Option<GeocodeProxy>,
}

struct GeocodeProxy {
    upstream: String,
    http: reqwest::Client,
    cache: Mutex<HashMap<(i32, i32), String>>,
    /// Serialises lookups so we never exceed one request per second upstream.
    last: Mutex<std::time::Instant>,
}

const GEOCODE_CACHE_MAX: usize = 20_000;

async fn geocode_handler(State(app): State<Arc<App>>, Path((lat, lon)): Path<(f64, f64)>) -> Result<([(axum::http::HeaderName, &'static str); 1], String), StatusCode> {
    let proxy = app.geocode.as_ref().ok_or(StatusCode::NOT_FOUND)?;
    if !(-90.0..=90.0).contains(&lat) || !(-180.0..=180.0).contains(&lon) {
        return Err(StatusCode::BAD_REQUEST);
    }
    let key = ((lat * 10_000.0).round() as i32, (lon * 10_000.0).round() as i32);
    let hdr = [(axum::http::header::CONTENT_TYPE, "text/plain; charset=utf-8")];
    if let Some(a) = proxy.cache.lock().await.get(&key) {
        return Ok((hdr, a.clone()));
    }
    {
        let mut last = proxy.last.lock().await;
        let wait = Duration::from_millis(1100).saturating_sub(last.elapsed());
        tokio::time::sleep(wait).await;
        *last = std::time::Instant::now();
    }
    let url = proxy.upstream.replace("{lat}", &format!("{:.4}", key.0 as f64 / 10_000.0)).replace("{lon}", &format!("{:.4}", key.1 as f64 / 10_000.0));
    let resp = proxy.http.get(url).send().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    if !resp.status().is_success() {
        return Err(StatusCode::BAD_GATEWAY);
    }
    let body = resp.bytes().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    let address = address_from_nominatim(&body).ok_or(StatusCode::NOT_FOUND)?;
    let mut cache = proxy.cache.lock().await;
    if cache.len() >= GEOCODE_CACHE_MAX {
        cache.clear();
    }
    cache.insert(key, address.clone());
    Ok((hdr, address))
}

/// Short, readable address from a Nominatim `jsonv2` reverse response:
/// "house number street, suburb, city, state postcode, country" when present,
/// otherwise its display_name.
fn address_from_nominatim(body: &[u8]) -> Option<String> {
    let v: serde_json::Value = serde_json::from_slice(body).ok()?;
    let a = v.get("address");
    let get = |k: &str| a.and_then(|a| a.get(k)).and_then(|x| x.as_str()).map(str::to_string);
    let street = match (get("house_number"), get("road").or_else(|| get("pedestrian")).or_else(|| get("highway"))) {
        (Some(n), Some(r)) => Some(format!("{n} {r}")),
        (None, Some(r)) => Some(r),
        _ => None,
    };
    let city = get("city").or_else(|| get("town")).or_else(|| get("village")).or_else(|| get("hamlet"));
    let region = match (get("state"), get("postcode")) {
        (Some(s), Some(p)) => Some(format!("{s} {p}")),
        (s, p) => s.or(p),
    };
    let parts: Vec<String> = [street, get("suburb"), city, region, get("country")].into_iter().flatten().collect();
    let out = if parts.len() >= 2 { parts.join(", ") } else { v.get("display_name")?.as_str()?.to_string() };
    let out: String = out.chars().filter(|c| !c.is_control()).take(300).collect();
    (!out.trim().is_empty()).then(|| out.trim().to_string())
}

struct TileProxy {
    upstream: String,
    http: reqwest::Client,
    cache: Mutex<HashMap<(u8, u32, u32), Bytes>>,
    webp_cache: Mutex<HashMap<(u8, u32, u32), Bytes>>,
}

const TILE_CACHE_MAX: usize = 20_000;

async fn tile(State(app): State<Arc<App>>, Path((z, x, y)): Path<(u8, u32, u32)>, uri: axum::http::Uri) -> Result<([(axum::http::HeaderName, &'static str); 1], Bytes), StatusCode> {
    let proxy = app.tiles.as_ref().ok_or(StatusCode::NOT_FOUND)?;
    if z > 19 || x >= 1u32 << z || y >= 1u32 << z {
        return Err(StatusCode::BAD_REQUEST);
    }
    // Newer apps ask for WebP (?f=webp): about half the bytes over Tor.
    let webp = uri.query().is_some_and(|q| q.split('&').any(|p| p == "f=webp"));
    if webp {
        let hdr = [(axum::http::header::CONTENT_TYPE, "image/webp")];
        if let Some(b) = proxy.webp_cache.lock().await.get(&(z, x, y)) {
            return Ok((hdr, b.clone()));
        }
        let png = png_tile(proxy, z, x, y).await?;
        let out = tokio::task::spawn_blocking(move || to_webp(&png)).await.ok().flatten().ok_or(StatusCode::BAD_GATEWAY)?;
        let mut cache = proxy.webp_cache.lock().await;
        if cache.len() >= TILE_CACHE_MAX {
            cache.clear();
        }
        cache.insert((z, x, y), out.clone());
        return Ok((hdr, out));
    }
    Ok(([(axum::http::header::CONTENT_TYPE, "image/png")], png_tile(proxy, z, x, y).await?))
}

/// Lossy WebP at a quality where map labels stay crisp.
fn to_webp(png: &[u8]) -> Option<Bytes> {
    let img = image::load_from_memory_with_format(png, image::ImageFormat::Png).ok()?.to_rgb8();
    let enc = webp::Encoder::from_rgb(img.as_raw(), img.width(), img.height());
    Some(Bytes::copy_from_slice(&enc.encode(82.0)))
}

async fn png_tile(proxy: &TileProxy, z: u8, x: u32, y: u32) -> Result<Bytes, StatusCode> {
    if let Some(b) = proxy.cache.lock().await.get(&(z, x, y)) {
        return Ok(b.clone());
    }
    let url = proxy.upstream.replace("{z}", &z.to_string()).replace("{x}", &x.to_string()).replace("{y}", &y.to_string());
    let resp = proxy.http.get(url).send().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    if !resp.status().is_success() {
        return Err(StatusCode::BAD_GATEWAY);
    }
    let bytes = resp.bytes().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    let mut cache = proxy.cache.lock().await;
    if cache.len() >= TILE_CACHE_MAX {
        cache.clear(); // simple and bounded
    }
    cache.insert((z, x, y), bytes.clone());
    Ok(bytes)
}

fn now_s() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_secs()
}

async fn sync(State(app): State<Arc<App>>, body: Bytes) -> Result<Vec<u8>, StatusCode> {
    let req: SyncRequest = postcard::from_bytes(&body).map_err(|_| StatusCode::BAD_REQUEST)?;
    let resp = app.store.lock().await.apply(req, now_s())?;
    postcard::to_allocvec(&resp).map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)
}

fn arg(name: &str) -> Option<String> {
    let args: Vec<String> = std::env::args().collect();
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1).cloned())
}

#[tokio::main(flavor = "multi_thread", worker_threads = 2)]
async fn main() {
    let listen = arg("--listen").unwrap_or_else(|| "127.0.0.1:8080".into());
    let ttl_s = arg("--ttl-hours").and_then(|v| v.parse::<u64>().ok()).unwrap_or(168) * 3600;
    let persist = arg("--persist");

    let store = persist
        .as_ref()
        .and_then(|p| std::fs::read(p).ok())
        .and_then(|raw| postcard::from_bytes::<Store>(&raw).ok())
        .unwrap_or_default();
    let tiles = arg("--tiles").map(|upstream| TileProxy {
        upstream,
        http: reqwest::Client::builder().user_agent(concat!("orbit-relay/", env!("CARGO_PKG_VERSION"))).build().expect("http client"),
        cache: Mutex::new(HashMap::new()),
        webp_cache: Mutex::new(HashMap::new()),
    });
    let geocode = arg("--geocode").map(|upstream| GeocodeProxy {
        upstream,
        http: reqwest::Client::builder()
            .user_agent(concat!("orbit-relay/", env!("CARGO_PKG_VERSION"), " (self-hosted location-sharing relay)"))
            .timeout(Duration::from_secs(10))
            .build()
            .expect("http client"),
        cache: Mutex::new(HashMap::new()),
        last: Mutex::new(std::time::Instant::now() - Duration::from_secs(2)),
    });
    let app = Arc::new(App { store: Mutex::new(store), tiles, geocode });

    // Housekeeping: expire old messages, snapshot to disk.
    {
        let app = app.clone();
        let persist = persist.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_secs(60)).await;
                let snapshot = {
                    let mut s = app.store.lock().await;
                    s.expire(now_s(), ttl_s);
                    persist.as_ref().map(|_| postcard::to_allocvec(&*s).unwrap_or_default())
                };
                if let (Some(p), Some(bytes)) = (&persist, snapshot) {
                    let tmp = format!("{p}.tmp");
                    if tokio::fs::write(&tmp, bytes).await.is_ok() {
                        let _ = tokio::fs::rename(&tmp, p).await;
                    }
                }
            }
        });
    }

    let router = Router::new().route(SYNC_PATH, post(sync)).route(&format!("{TILE_PATH}/{{z}}/{{x}}/{{y}}"), get(tile))
        .route(&format!("{GEOCODE_PATH}/{{lat}}/{{lon}}"), get(geocode_handler)).layer(DefaultBodyLimit::max(MAX_REQUEST)).with_state(app);
    let listener = tokio::net::TcpListener::bind(&listen).await.expect("bind");
    eprintln!("orbit-relay listening on {listen} (expose it only as a Tor onion service)");
    axum::serve(listener, router).with_graceful_shutdown(async { let _ = tokio::signal::ctrl_c().await; }).await.unwrap();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nominatim_address() {
        let body = br#"{"display_name":"5th St, SoMa, San Francisco, CA, USA","address":{"house_number":"901","road":"Market Street","suburb":"SoMa","city":"San Francisco","state":"California","postcode":"94103","country":"United States"}}"#;
        assert_eq!(address_from_nominatim(body).unwrap(), "901 Market Street, SoMa, San Francisco, California 94103, United States");
        assert_eq!(address_from_nominatim(br#"{"display_name":"Somewhere remote"}"#).unwrap(), "Somewhere remote");
        assert!(address_from_nominatim(br#"{"error":"Unable to geocode"}"#).is_none());
    }

    #[test]
    fn store_roundtrip_and_ttl() {
        let mb = "0123456789abcdef0123456789abcdef".to_string();
        let mut s = Store::default();
        let r = s.apply(SyncRequest { posts: vec![(mb.clone(), vec![1, 2, 3])], fetch: vec![(mb.clone(), 0)] }, 100).unwrap();
        assert_eq!(r.items, vec![(mb.clone(), 1, vec![1, 2, 3])]);
        let r = s.apply(SyncRequest { posts: vec![], fetch: vec![(mb.clone(), 1)] }, 100).unwrap();
        assert!(r.items.is_empty());
        s.expire(100 + 10, 5);
        assert!(s.boxes.is_empty());
        assert!(s.apply(SyncRequest { posts: vec![("bad".into(), vec![])], fetch: vec![] }, 0).is_err());
    }
}
