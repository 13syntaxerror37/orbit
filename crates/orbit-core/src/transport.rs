//! How sync requests reach the relay.
//!
//! Production: `TorTransport` — embedded Arti (pure-Rust Tor) talking to the
//! relay's .onion address. Nothing leaves the phone outside Tor, and the relay
//! never learns users' IP addresses.
//!
//! The Tor client bootstraps on demand and can be put into dormant mode when
//! the app is backgrounded, so it costs nothing between syncs.

use std::collections::HashMap;
use std::sync::Mutex;

use crate::error::OrbitError;
use crate::wire::{SyncRequest, SyncResponse, SYNC_PATH};

/// Tile-loading counters for the map speed test (test builds read them).
pub mod stats {
    use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
    pub static CONNECTS: AtomicU64 = AtomicU64::new(0);
    pub static CONNECT_MS: AtomicU64 = AtomicU64::new(0);
    pub static REUSED: AtomicU64 = AtomicU64::new(0);
    pub static BATCHES: AtomicU64 = AtomicU64::new(0);
    pub static TILES: AtomicU64 = AtomicU64::new(0);
    pub static BYTES: AtomicU64 = AtomicU64::new(0);
    pub static BATCH_MS: AtomicU64 = AtomicU64::new(0);
    pub static BATCH_MS_MAX: AtomicU64 = AtomicU64::new(0);
    pub static FIRST_BYTE_MS: AtomicU64 = AtomicU64::new(0);

    pub fn batch(ms: u64, tiles: u64, bytes: u64, first_byte_ms: u64) {
        BATCHES.fetch_add(1, Relaxed);
        TILES.fetch_add(tiles, Relaxed);
        BYTES.fetch_add(bytes, Relaxed);
        BATCH_MS.fetch_add(ms, Relaxed);
        BATCH_MS_MAX.fetch_max(ms, Relaxed);
        FIRST_BYTE_MS.fetch_add(first_byte_ms, Relaxed);
    }

    /// One line, then reset.
    pub fn take() -> String {
        let g = |a: &AtomicU64| a.swap(0, Relaxed);
        let (c, cms, r, b, t, by, bms, bmax, fb) = (g(&CONNECTS), g(&CONNECT_MS), g(&REUSED), g(&BATCHES), g(&TILES), g(&BYTES), g(&BATCH_MS), g(&BATCH_MS_MAX), g(&FIRST_BYTE_MS));
        let avg = |x: u64, n: u64| if n == 0 { 0 } else { x / n };
        format!(
            "new streams {c} (avg {} ms), reused {r}; batches {b}, tiles {t}, {} KB, avg batch {} ms (first byte {} ms), worst {bmax} ms",
            avg(cms, c), by / 1024, avg(bms, b), avg(fb, b)
        )
    }
}

pub trait Transport: Send + Sync {
    fn sync(&self, req: &SyncRequest) -> Result<SyncResponse, OrbitError>;
    /// Plain GET against the relay (used for map tiles, so tile requests are
    /// routed through Tor too and never reveal where you are looking).
    fn get(&self, _path: &str) -> Result<Vec<u8>, OrbitError> {
        Err(OrbitError::Network("not supported by this transport".into()))
    }
    /// Several GETs on one connection (HTTP/1.1 pipelining): over Tor this
    /// saves a stream setup round trip per request, which is most of the time
    /// a map tile takes.
    fn get_many(&self, paths: &[String]) -> Vec<Result<Vec<u8>, OrbitError>> {
        paths.iter().map(|p| self.get(p)).collect()
    }
    /// Download a file of the published app build (see updates.rs) into `out`,
    /// at most `max` bytes. Returns its length.
    fn fetch_update(&self, _file: &str, _max: u64, _out: &mut dyn std::io::Write) -> Result<u64, OrbitError> {
        Err(OrbitError::Network("not supported by this transport".into()))
    }
    /// Hint that the app went to background/foreground.
    fn set_active(&self, _active: bool) {}
    /// Start (once) a local HTTPS proxy whose connections go out over Tor,
    /// for the offline map engine's downloads. Returns its port on 127.0.0.1.
    fn map_proxy(&self) -> Result<u16, OrbitError> {
        Err(OrbitError::Network("not supported by this transport".into()))
    }
}

/// Reads an HTTP CONNECT request head (`CONNECT host:443 HTTP/1.1 ... \r\n\r\n`)
/// and returns the host. Only port 443 is allowed: the proxy carries the map
/// engine's HTTPS downloads and nothing else.
pub(crate) fn parse_connect(head: &[u8]) -> Result<String, &'static str> {
    let text = std::str::from_utf8(head).map_err(|_| "not text")?;
    let line = text.lines().next().ok_or("empty")?;
    let mut parts = line.split(' ');
    if parts.next() != Some("CONNECT") {
        return Err("only CONNECT");
    }
    let target = parts.next().ok_or("no target")?;
    let (host, port) = target.rsplit_once(':').ok_or("no port")?;
    if port != "443" {
        return Err("only port 443");
    }
    let ok = !host.is_empty()
        && host.len() <= 253
        && host.chars().all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-')
        && !host.ends_with(".onion");
    if !ok {
        return Err("bad host");
    }
    Ok(host.to_ascii_lowercase())
}

/// In-process relay, for tests and the demo.
#[derive(Default)]
pub struct MemoryTransport {
    boxes: Mutex<HashMap<String, Vec<(u64, Vec<u8>)>>>,
}

impl Transport for MemoryTransport {
    fn sync(&self, req: &SyncRequest) -> Result<SyncResponse, OrbitError> {
        let mut boxes = self.boxes.lock().unwrap();
        for (mb, blob) in &req.posts {
            let v = boxes.entry(mb.clone()).or_default();
            let seq = v.last().map(|x| x.0 + 1).unwrap_or(1);
            v.push((seq, blob.clone()));
        }
        let mut items = vec![];
        for (mb, after) in &req.fetch {
            if let Some(v) = boxes.get(mb) {
                items.extend(v.iter().filter(|(s, _)| s > after).map(|(s, b)| (mb.clone(), *s, b.clone())));
            }
        }
        Ok(SyncResponse { items })
    }
}

pub(crate) fn encode_http_get(host: &str, path: &str) -> Vec<u8> {
    format!("GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n").into_bytes()
}

#[allow(dead_code)]
pub(crate) fn encode_http_gets(host: &str, paths: &[String]) -> Vec<u8> {
    let mut out = String::new();
    for (i, path) in paths.iter().enumerate() {
        let conn = if i + 1 == paths.len() { "close" } else { "keep-alive" };
        out.push_str(&format!("GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: {conn}\r\n\r\n"));
    }
    out.into_bytes()
}

/// Pipelined GETs that keep the connection open afterwards, so the next batch
/// of map tiles can reuse it without another Tor stream setup.
pub(crate) fn encode_http_gets_keepalive(host: &str, paths: &[String]) -> Vec<u8> {
    let mut out = String::new();
    for path in paths {
        out.push_str(&format!("GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: keep-alive\r\n\r\n"));
    }
    out.into_bytes()
}

/// The first complete response in `buf`, once all of it has arrived:
/// (result, bytes it used, whether the server will close the connection).
pub(crate) fn take_response(buf: &[u8]) -> Option<(Result<Vec<u8>, OrbitError>, usize, bool)> {
    let split = buf.windows(4).position(|w| w == b"\r\n\r\n")?;
    let head = std::str::from_utf8(&buf[..split]).ok()?.to_ascii_lowercase();
    let len = head.lines().find_map(|l| l.strip_prefix("content-length:").and_then(|v| v.trim().parse::<usize>().ok()))?;
    let end = split + 4 + len;
    if buf.len() < end {
        return None;
    }
    let close = head.lines().any(|l| l.starts_with("connection:") && l.contains("close"));
    Some((decode_http_response(&buf[..end]), end, close))
}

/// Split pipelined responses (each must carry Content-Length). Responses that
/// never arrived come back as errors, so callers can retry them one by one.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn decode_http_responses(raw: &[u8], n: usize) -> Vec<Result<Vec<u8>, OrbitError>> {
    let mut out = Vec::with_capacity(n);
    let mut rest = raw;
    while out.len() < n {
        let Some(split) = rest.windows(4).position(|w| w == b"\r\n\r\n") else { break };
        let Ok(head) = std::str::from_utf8(&rest[..split]) else { break };
        let len = head.lines().find_map(|l| l.to_ascii_lowercase().strip_prefix("content-length:").and_then(|v| v.trim().parse::<usize>().ok()));
        let Some(len) = len else { break };
        let end = split + 4 + len;
        if end > rest.len() {
            break;
        }
        out.push(decode_http_response(&rest[..end]));
        rest = &rest[end..];
    }
    while out.len() < n {
        out.push(Err(OrbitError::Network("no response".into())));
    }
    out
}

pub(crate) fn encode_http_request(host: &str, body: &[u8]) -> Vec<u8> {
    let mut req = format!(
        "POST {SYNC_PATH} HTTP/1.1\r\nHost: {host}\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    )
    .into_bytes();
    req.extend_from_slice(body);
    req
}

pub(crate) fn decode_http_response(raw: &[u8]) -> Result<Vec<u8>, OrbitError> {
    let split = raw.windows(4).position(|w| w == b"\r\n\r\n").ok_or_else(|| OrbitError::Network("malformed response".into()))?;
    let head = std::str::from_utf8(&raw[..split]).map_err(|_| OrbitError::Network("bad header".into()))?;
    let status = head.split_whitespace().nth(1).unwrap_or("");
    if status != "200" {
        return Err(OrbitError::Network(format!("relay returned {status}")));
    }
    let body = &raw[split + 4..];
    let len = head
        .lines()
        .find_map(|l| l.to_ascii_lowercase().strip_prefix("content-length:").map(|v| v.trim().parse::<usize>()))
        .transpose()
        .map_err(|_| OrbitError::Network("bad content-length".into()))?;
    Ok(match len {
        Some(n) if n <= body.len() => body[..n].to_vec(),
        Some(_) => return Err(OrbitError::Network("truncated response".into())),
        None => body.to_vec(),
    })
}

pub(crate) fn split_url(url: &str) -> Result<(String, u16), OrbitError> {
    let rest = url.strip_prefix("http://").ok_or_else(|| OrbitError::Invalid("relay must be http://<host>[:port] (Tor provides encryption)".into()))?;
    let rest = rest.trim_end_matches('/');
    match rest.rsplit_once(':') {
        Some((h, p)) => Ok((h.to_string(), p.parse().map_err(|_| OrbitError::Invalid("bad port".into()))?)),
        None => Ok((rest.to_string(), 80)),
    }
}

/// Development only: plain TCP to a relay on this machine (loopback). Refuses
/// any non-loopback host so it can never silently bypass Tor.
pub struct LoopbackTransport {
    host: String,
    port: u16,
    idle: Mutex<Vec<std::net::TcpStream>>,
}

impl LoopbackTransport {
    pub fn new(url: &str) -> Result<Self, OrbitError> {
        let (host, port) = split_url(url)?;
        if !matches!(host.as_str(), "127.0.0.1" | "localhost" | "[::1]" | "10.0.2.2") {
            return Err(OrbitError::Invalid("non-Tor transport is only allowed for local development".into()));
        }
        Ok(Self { host, port, idle: Mutex::new(Vec::new()) })
    }
}

impl LoopbackTransport {
    fn roundtrip(&self, request: &[u8]) -> Result<Vec<u8>, OrbitError> {
        decode_http_response(&self.raw(request)?)
    }

    fn raw(&self, request: &[u8]) -> Result<Vec<u8>, OrbitError> {
        use std::io::{Read, Write};
        let host = self.host.trim_matches(|c| c == '[' || c == ']');
        let mut s = std::net::TcpStream::connect((host, self.port)).map_err(|e| OrbitError::Network(e.to_string()))?;
        s.set_read_timeout(Some(std::time::Duration::from_secs(20))).ok();
        s.write_all(request).map_err(|e| OrbitError::Network(e.to_string()))?;
        let mut raw = vec![];
        s.read_to_end(&mut raw).map_err(|e| OrbitError::Network(e.to_string()))?;
        Ok(raw)
    }
}

impl Transport for LoopbackTransport {
    fn sync(&self, req: &SyncRequest) -> Result<SyncResponse, OrbitError> {
        let body = postcard::to_allocvec(req).map_err(|e| OrbitError::Invalid(e.to_string()))?;
        let body = self.roundtrip(&encode_http_request(&self.host, &body))?;
        postcard::from_bytes(&body).map_err(|e| OrbitError::Network(e.to_string()))
    }

    fn get(&self, path: &str) -> Result<Vec<u8>, OrbitError> {
        self.roundtrip(&encode_http_get(&self.host, path))
    }

    /// Emulator test: the "published" build is served on port 8099 of the same
    /// loopback host as the relay.
    fn fetch_update(&self, file: &str, max: u64, out: &mut dyn std::io::Write) -> Result<u64, OrbitError> {
        let dev = Self { host: self.host.clone(), port: 8099, idle: Mutex::new(Vec::new()) };
        let body = dev.roundtrip(&encode_http_get(&self.host, &format!("/{file}")))?;
        if body.len() as u64 > max {
            return Err(OrbitError::Network("update file is too large".into()));
        }
        out.write_all(&body)?;
        Ok(body.len() as u64)
    }

    /// Same keep-alive pipelining as over Tor, so tests exercise it.
    fn get_many(&self, paths: &[String]) -> Vec<Result<Vec<u8>, OrbitError>> {
        use std::io::{Read, Write};
        let mut out = Vec::with_capacity(paths.len());
        for fresh in [false, true] {
            if out.len() == paths.len() {
                break;
            }
            let stream = if fresh {
                let host = self.host.trim_matches(|c| c == '[' || c == ']');
                std::net::TcpStream::connect((host, self.port)).ok()
            } else {
                self.idle.lock().unwrap().pop()
            };
            let Some(mut stream) = stream else { continue };
            stream.set_read_timeout(Some(std::time::Duration::from_secs(20))).ok();
            let want = paths.len() - out.len();
            if stream.write_all(&encode_http_gets_keepalive(&self.host, &paths[out.len()..])).is_err() {
                continue;
            }
            let (mut buf, mut chunk, mut close, mut got) = (Vec::new(), vec![0u8; 32 * 1024], false, 0);
            while got < want && !close {
                while let Some((r, used, c)) = take_response(&buf) {
                    buf.drain(..used);
                    out.push(r);
                    got += 1;
                    close |= c;
                    if got == want || close {
                        break;
                    }
                }
                if got == want || close {
                    break;
                }
                match stream.read(&mut chunk) {
                    Ok(0) | Err(_) => close = true,
                    Ok(k) => buf.extend_from_slice(&chunk[..k]),
                }
            }
            if !close && got == want && buf.is_empty() {
                self.idle.lock().unwrap().push(stream);
            }
        }
        while out.len() < paths.len() {
            out.push(Err(OrbitError::Network("no response".into())));
        }
        out
    }
}

#[cfg(feature = "tor")]
pub use tor::TorTransport;

#[cfg(feature = "tor")]
mod tor {
    use super::*;
    use crate::updates::{github_url, parse_head, RELEASE_HOST, RELEASE_PATH};
    use arti_client::config::TorClientConfigBuilder;
    use arti_client::{BootstrapBehavior, DormantMode, TorClient};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    pub struct TorTransport {
        rt: tokio::runtime::Runtime,
        client: std::sync::Arc<TorClient<tor_rtcompat::PreferredRuntime>>,
        host: String,
        port: u16,
        /// Open streams to the relay, kept for reuse by the next tile batch.
        idle: std::sync::Mutex<Vec<(arti_client::DataStream, std::time::Instant)>>,
        /// Port of the map download proxy, once started.
        proxy: std::sync::Mutex<Option<u16>>,
    }

    /// Kept-open streams are dropped after this long unused, and at most this many are kept.
    const IDLE_FOR: std::time::Duration = std::time::Duration::from_secs(50);
    const IDLE_MAX: usize = 8;

    /// Send pipelined requests and read up to `n` responses. Returns what
    /// arrived and whether the stream can be used again.
    async fn exchange(stream: &mut arti_client::DataStream, req: &[u8], n: usize) -> (Vec<Result<Vec<u8>, OrbitError>>, bool, u64) {
        let mut out = Vec::with_capacity(n);
        let t0 = std::time::Instant::now();
        let mut first_byte = 0;
        if stream.write_all(req).await.is_err() || stream.flush().await.is_err() {
            return (out, false, 0);
        }
        let mut buf = Vec::new();
        let mut chunk = vec![0u8; 32 * 1024];
        let mut close = false;
        while out.len() < n && !close {
            while let Some((r, used, c)) = take_response(&buf) {
                buf.drain(..used);
                out.push(r);
                close |= c;
                if out.len() == n || close {
                    break;
                }
            }
            if out.len() == n || close {
                break;
            }
            match stream.read(&mut chunk).await {
                Ok(0) | Err(_) => close = true,
                Ok(k) => {
                    if first_byte == 0 {
                        first_byte = t0.elapsed().as_millis() as u64;
                    }
                    buf.extend_from_slice(&chunk[..k])
                }
            }
        }
        let reusable = !close && out.len() == n && buf.is_empty();
        (out, reusable, first_byte)
    }

    impl TorTransport {
        fn take_idle(&self) -> Option<arti_client::DataStream> {
            let mut idle = self.idle.lock().unwrap();
            idle.retain(|(_, t)| t.elapsed() < IDLE_FOR);
            idle.pop().map(|(s, _)| s)
        }

        fn put_idle(&self, s: arti_client::DataStream) {
            let mut idle = self.idle.lock().unwrap();
            if idle.len() < IDLE_MAX {
                idle.push((s, std::time::Instant::now()));
            }
        }
    }

    impl TorTransport {
        /// `state_dir`/`cache_dir` should be app-private directories
        /// (Android: filesDir/cacheDir, iOS: Application Support/Caches).
        pub fn new(relay_url: &str, state_dir: &str, cache_dir: &str) -> Result<Self, OrbitError> {
            let (host, port) = split_url(relay_url)?;
            if !host.ends_with(".onion") {
                return Err(OrbitError::Invalid("relay must be a .onion address".into()));
            }
            // Arti uses rustls, which needs a process-wide crypto provider.
            // Without this the app panics at startup (found by the iOS simulator test).
            let _ = rustls::crypto::ring::default_provider().install_default();
            // Two worker threads are plenty; they sleep when idle.
            let rt = tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .thread_name("orbit-tor")
                .build()
                .map_err(|e| OrbitError::Network(e.to_string()))?;
            let mut cfg = TorClientConfigBuilder::from_directories(state_dir, cache_dir);
            cfg.address_filter().allow_onion_addrs(true);
            let cfg = cfg.build().map_err(|e| OrbitError::Network(e.to_string()))?;
            let client = rt.block_on(async {
                TorClient::builder()
                    .config(cfg)
                    .bootstrap_behavior(BootstrapBehavior::OnDemand)
                    .create_unbootstrapped()
            })
            .map_err(|e| OrbitError::Network(e.to_string()))?;
            Ok(Self { rt, client, host, port, idle: std::sync::Mutex::new(Vec::new()), proxy: std::sync::Mutex::new(None) })
        }
    }

    impl TorTransport {
        fn roundtrip(&self, request: &[u8]) -> Result<Vec<u8>, OrbitError> {
            decode_http_response(&self.raw(request)?)
        }

        fn raw(&self, request: &[u8]) -> Result<Vec<u8>, OrbitError> {
            self.rt.block_on(async {
                let fut = async {
                    let mut stream = self.client.connect((self.host.as_str(), self.port)).await.map_err(|e| OrbitError::Network(e.to_string()))?;
                    stream.write_all(request).await?;
                    stream.flush().await?;
                    let mut raw = vec![];
                    stream.read_to_end(&mut raw).await?;
                    Ok::<_, OrbitError>(raw)
                };
                tokio::time::timeout(std::time::Duration::from_secs(90), fut)
                    .await
                    .map_err(|_| OrbitError::Network("timed out".into()))?
            })
        }
    }

    /// A silent connection is given up after this long.
    const STALL: std::time::Duration = std::time::Duration::from_secs(60);

    impl TorTransport {
        /// HTTPS GET through a Tor exit, following GitHub's redirect to the
        /// file. TLS is checked against Mozilla's root list, so the exit relay
        /// can neither read nor change anything.
        async fn https_download(&self, mut url: String, max: u64, out: &mut dyn std::io::Write) -> Result<u64, OrbitError> {
            let net = |e: &dyn std::fmt::Display| OrbitError::Network(e.to_string());
            let stalled = || OrbitError::Network("timed out".into());
            let roots = rustls::RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
            let tls = tokio_rustls::TlsConnector::from(std::sync::Arc::new(
                rustls::ClientConfig::builder().with_root_certificates(roots).with_no_client_auth(),
            ));
            for _ in 0..4 {
                let (host, path) = github_url(&url)?;
                let name = rustls::pki_types::ServerName::try_from(host.clone()).map_err(|e| net(&e))?;
                let req = format!("GET {path} HTTP/1.1\r\nHost: {host}\r\nUser-Agent: orbit\r\nAccept: */*\r\nConnection: close\r\n\r\n");
                let open = async {
                    let tcp = self.client.connect((host.as_str(), 443)).await.map_err(|e| net(&e))?;
                    let mut s = tls.connect(name, tcp).await.map_err(|e| net(&e))?;
                    s.write_all(req.as_bytes()).await.map_err(|e| net(&e))?;
                    s.flush().await.map_err(|e| net(&e))?;
                    Ok::<_, OrbitError>(s)
                };
                // The first connection may also have to start Tor.
                let mut s = tokio::time::timeout(std::time::Duration::from_secs(90), open).await.map_err(|_| stalled())??;
                let mut buf = Vec::new();
                let mut chunk = vec![0u8; 32 * 1024];
                let (head, body) = loop {
                    if let Some(h) = parse_head(&buf) {
                        break h?;
                    }
                    if buf.len() > 64 * 1024 {
                        return Err(OrbitError::Network("malformed response".into()));
                    }
                    let k = tokio::time::timeout(STALL, s.read(&mut chunk)).await.map_err(|_| stalled())?.map_err(|e| net(&e))?;
                    if k == 0 {
                        return Err(OrbitError::Network("no response".into()));
                    }
                    buf.extend_from_slice(&chunk[..k]);
                };
                match (head.status, head.location) {
                    (301 | 302 | 303 | 307 | 308, Some(to)) => {
                        url = to;
                        continue;
                    }
                    (200, _) => {}
                    (404, _) => return Err(OrbitError::NotFound("no published update".into())),
                    (code, _) => return Err(OrbitError::Network(format!("update server returned {code}"))),
                }
                let len = head.len.ok_or_else(|| OrbitError::Network("update server sent no length".into()))?;
                if len > max {
                    return Err(OrbitError::Network("update file is too large".into()));
                }
                let first = &buf[body..];
                let mut got = (first.len() as u64).min(len);
                out.write_all(&first[..got as usize])?;
                while got < len {
                    let k = tokio::time::timeout(STALL, s.read(&mut chunk)).await.map_err(|_| stalled())?.map_err(|e| net(&e))?;
                    if k == 0 {
                        return Err(OrbitError::Network("the connection was cut off, please try again".into()));
                    }
                    let k = (k as u64).min(len - got) as usize;
                    out.write_all(&chunk[..k])?;
                    got += k as u64;
                }
                return Ok(len);
            }
            Err(OrbitError::Network("too many redirects".into()))
        }
    }

    impl Transport for TorTransport {
        fn sync(&self, req: &SyncRequest) -> Result<SyncResponse, OrbitError> {
            let body = postcard::to_allocvec(req).map_err(|e| OrbitError::Invalid(e.to_string()))?;
            let body = self.roundtrip(&encode_http_request(&self.host, &body))?;
            postcard::from_bytes(&body).map_err(|e| OrbitError::Network(e.to_string()))
        }

        fn get(&self, path: &str) -> Result<Vec<u8>, OrbitError> {
            self.get_many(&[path.to_string()]).pop().unwrap_or_else(|| Err(OrbitError::Network("no response".into())))
        }

        /// Map tiles: pipelined on a kept-open stream when one is idle, so a
        /// batch costs one round trip through Tor instead of two.
        fn get_many(&self, paths: &[String]) -> Vec<Result<Vec<u8>, OrbitError>> {
            let mut out: Vec<Result<Vec<u8>, OrbitError>> = Vec::with_capacity(paths.len());
            let fut = async {
                // At most: one try on an idle stream, then one on a fresh stream.
                for fresh in [false, true] {
                    if out.len() == paths.len() {
                        break;
                    }
                    let t0 = std::time::Instant::now();
                    let mut stream = if fresh {
                        let r = self.client.connect((self.host.as_str(), self.port)).await;
                        stats::CONNECTS.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        stats::CONNECT_MS.fetch_add(t0.elapsed().as_millis() as u64, std::sync::atomic::Ordering::Relaxed);
                        match r {
                            Ok(s) => s,
                            Err(e) => {
                                while out.len() < paths.len() {
                                    out.push(Err(OrbitError::Network(e.to_string())));
                                }
                                break;
                            }
                        }
                    } else {
                        match self.take_idle() {
                            Some(s) => {
                                stats::REUSED.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                                s
                            }
                            None => continue,
                        }
                    };
                    let t1 = std::time::Instant::now();
                    let req = encode_http_gets_keepalive(&self.host, &paths[out.len()..]);
                    let want = paths.len() - out.len();
                    let (got, reusable, first_byte) = exchange(&mut stream, &req, want).await;
                    let bytes: usize = got.iter().map(|r| r.as_ref().map_or(0, |b| b.len())).sum();
                    stats::batch(t1.elapsed().as_millis() as u64, got.iter().filter(|r| r.is_ok()).count() as u64, bytes as u64, first_byte);
                    out.extend(got);
                    if reusable {
                        self.put_idle(stream);
                    }
                }
            };
            let finished = self.rt.block_on(async { tokio::time::timeout(std::time::Duration::from_secs(45), fut).await.is_ok() });
            let why = if finished { "no response" } else { "timed out" };
            while out.len() < paths.len() {
                out.push(Err(OrbitError::Network(why.into())));
            }
            out
        }

        fn fetch_update(&self, file: &str, max: u64, out: &mut dyn std::io::Write) -> Result<u64, OrbitError> {
            self.rt.block_on(self.https_download(format!("https://{RELEASE_HOST}{RELEASE_PATH}{file}"), max, out))
        }

        fn set_active(&self, active: bool) {
            if !active {
                self.idle.lock().unwrap().clear();
            }
            // Soft dormancy stops background circuit building while the app
            // is idle; it resumes instantly on the next connect.
            let _guard = self.rt.enter();
            self.client.set_dormant(if active { DormantMode::Normal } else { DormantMode::Soft });
        }

        fn map_proxy(&self) -> Result<u16, OrbitError> {
            let mut started = self.proxy.lock().unwrap();
            if let Some(p) = *started {
                return Ok(p);
            }
            let listener = self.rt.block_on(tokio::net::TcpListener::bind(("127.0.0.1", 0)))?;
            let port = listener.local_addr()?.port();
            let client = self.client.clone();
            self.rt.spawn(async move {
                loop {
                    let Ok((sock, peer)) = listener.accept().await else {
                        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
                        continue;
                    };
                    if !peer.ip().is_loopback() {
                        continue;
                    }
                    let client = client.clone();
                    tokio::spawn(async move {
                        let _ = proxy_one(client, sock).await;
                    });
                }
            });
            *started = Some(port);
            Ok(port)
        }
    }

    /// One proxied connection: read the CONNECT head, open a Tor stream to
    /// the host (the exit resolves the name, so DNS never leaves Tor either),
    /// answer 200 and copy bytes both ways. TLS runs end to end inside.
    async fn proxy_one(client: std::sync::Arc<TorClient<tor_rtcompat::PreferredRuntime>>, mut sock: tokio::net::TcpStream) -> std::io::Result<()> {
        let mut head = Vec::with_capacity(512);
        let mut b = [0u8; 512];
        while !head.windows(4).any(|w| w == b"\r\n\r\n") {
            let n = tokio::time::timeout(std::time::Duration::from_secs(10), sock.read(&mut b)).await.map_err(|_| std::io::ErrorKind::TimedOut)??;
            if n == 0 || head.len() > 8192 {
                return Ok(());
            }
            head.extend_from_slice(&b[..n]);
        }
        let host = match parse_connect(&head) {
            Ok(h) => h,
            Err(_) => {
                sock.write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n").await?;
                return Ok(());
            }
        };
        let open = tokio::time::timeout(std::time::Duration::from_secs(90), client.connect((host.as_str(), 443))).await;
        let mut tor = match open {
            Ok(Ok(s)) => s,
            _ => {
                sock.write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n").await?;
                return Ok(());
            }
        };
        sock.write_all(b"HTTP/1.1 200 Connection established\r\n\r\n").await?;
        tokio::io::copy_bidirectional(&mut sock, &mut tor).await?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn map_proxy_connect_only() {
        assert_eq!(parse_connect(b"CONNECT cdn-us-1.comaps.app:443 HTTP/1.1\r\nHost: x\r\n\r\n"), Ok("cdn-us-1.comaps.app".into()));
        assert!(parse_connect(b"CONNECT example.com:80 HTTP/1.1\r\n\r\n").is_err());
        assert!(parse_connect(b"GET http://example.com/ HTTP/1.1\r\n\r\n").is_err());
        assert!(parse_connect(b"CONNECT abc.onion:443 HTTP/1.1\r\n\r\n").is_err());
        assert!(parse_connect(b"CONNECT a b:443 HTTP/1.1\r\n\r\n").is_err());
    }

    #[test]
    fn http_codec() {
        let raw = b"HTTP/1.1 200 OK\r\ncontent-length: 3\r\n\r\nabcXX";
        assert_eq!(decode_http_response(raw).unwrap(), b"abc");
        assert!(decode_http_response(b"HTTP/1.1 500 x\r\n\r\n").is_err());
    }

    #[test]
    fn pipelined_codec() {
        let raw = b"HTTP/1.1 200 OK\r\ncontent-length: 2\r\n\r\nabHTTP/1.1 502 Bad\r\ncontent-length: 0\r\n\r\nHTTP/1.1 200 OK\r\ncontent-length: 1\r\n\r\nz";
        let r = decode_http_responses(raw, 4);
        assert_eq!(r[0].as_deref().unwrap(), b"ab");
        assert!(r[1].is_err());
        assert_eq!(r[2].as_deref().unwrap(), b"z");
        assert!(r[3].is_err());
    }

    #[test]
    fn incremental_response() {
        let one = b"HTTP/1.1 200 OK\r\ncontent-length: 3\r\n\r\nabc";
        assert!(take_response(&one[..20]).is_none());
        let (r, used, close) = take_response(one).unwrap();
        assert_eq!((r.unwrap(), used, close), (b"abc".to_vec(), one.len(), false));
        let closing = b"HTTP/1.1 200 OK\r\nConnection: close\r\ncontent-length: 0\r\n\r\n";
        assert!(take_response(closing).unwrap().2);
    }

    #[test]
    fn loopback_only() {
        assert!(LoopbackTransport::new("http://127.0.0.1:8080").is_ok());
        assert!(LoopbackTransport::new("http://example.com").is_err());
    }
}
