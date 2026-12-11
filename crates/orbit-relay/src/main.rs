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
//! Usage: orbit-relay [--listen 127.0.0.1:8080] [--ttl-hours 168] [--persist relay.db] [--tiles URL]

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Bytes;
use axum::extract::{DefaultBodyLimit, Path, State};
use axum::http::StatusCode;
use axum::routing::{get, post};
use axum::Router;
use orbit_core::wire::{valid_mailbox, SyncRequest, SyncResponse, MAX_BLOB, MAX_REQUEST, SYNC_PATH, TILE_PATH};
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
}

struct TileProxy {
    upstream: String,
    http: reqwest::Client,
    cache: Mutex<HashMap<(u8, u32, u32), Bytes>>,
}

const TILE_CACHE_MAX: usize = 20_000;

async fn tile(State(app): State<Arc<App>>, Path((z, x, y)): Path<(u8, u32, u32)>) -> Result<([(axum::http::HeaderName, &'static str); 1], Bytes), StatusCode> {
    let proxy = app.tiles.as_ref().ok_or(StatusCode::NOT_FOUND)?;
    if z > 19 || x >= 1u32 << z || y >= 1u32 << z {
        return Err(StatusCode::BAD_REQUEST);
    }
    let hdr = [(axum::http::header::CONTENT_TYPE, "image/png")];
    if let Some(b) = proxy.cache.lock().await.get(&(z, x, y)) {
        return Ok((hdr, b.clone()));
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
    Ok((hdr, bytes))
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
    });
    let app = Arc::new(App { store: Mutex::new(store), tiles });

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

    let router = Router::new().route(SYNC_PATH, post(sync)).route(&format!("{TILE_PATH}/{{z}}/{{x}}/{{y}}"), get(tile)).layer(DefaultBodyLimit::max(MAX_REQUEST)).with_state(app);
    let listener = tokio::net::TcpListener::bind(&listen).await.expect("bind");
    eprintln!("orbit-relay listening on {listen} (expose it only as a Tor onion service)");
    axum::serve(listener, router).with_graceful_shutdown(async { let _ = tokio::signal::ctrl_c().await; }).await.unwrap();
}

#[cfg(test)]
mod tests {
    use super::*;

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
