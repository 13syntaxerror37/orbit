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
    /// Hint that the app went to background/foreground.
    fn set_active(&self, _active: bool) {}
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

pub(crate) fn encode_http_gets(host: &str, paths: &[String]) -> Vec<u8> {
    let mut out = String::new();
    for (i, path) in paths.iter().enumerate() {
        let conn = if i + 1 == paths.len() { "close" } else { "keep-alive" };
        out.push_str(&format!("GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: {conn}\r\n\r\n"));
    }
    out.into_bytes()
}

/// Split pipelined responses (each must carry Content-Length). Responses that
/// never arrived come back as errors, so callers can retry them one by one.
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
}

impl LoopbackTransport {
    pub fn new(url: &str) -> Result<Self, OrbitError> {
        let (host, port) = split_url(url)?;
        if !matches!(host.as_str(), "127.0.0.1" | "localhost" | "[::1]" | "10.0.2.2") {
            return Err(OrbitError::Invalid("non-Tor transport is only allowed for local development".into()));
        }
        Ok(Self { host, port })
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

    fn get_many(&self, paths: &[String]) -> Vec<Result<Vec<u8>, OrbitError>> {
        match self.raw(&encode_http_gets(&self.host, paths)) {
            Ok(raw) => decode_http_responses(&raw, paths.len()),
            Err(e) => paths.iter().map(|_| Err(OrbitError::Network(e.to_string()))).collect(),
        }
    }
}

#[cfg(feature = "tor")]
pub use tor::TorTransport;

#[cfg(feature = "tor")]
mod tor {
    use super::*;
    use arti_client::config::TorClientConfigBuilder;
    use arti_client::{BootstrapBehavior, DormantMode, TorClient};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    pub struct TorTransport {
        rt: tokio::runtime::Runtime,
        client: std::sync::Arc<TorClient<tor_rtcompat::PreferredRuntime>>,
        host: String,
        port: u16,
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
            Ok(Self { rt, client, host, port })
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

    impl Transport for TorTransport {
        fn sync(&self, req: &SyncRequest) -> Result<SyncResponse, OrbitError> {
            let body = postcard::to_allocvec(req).map_err(|e| OrbitError::Invalid(e.to_string()))?;
            let body = self.roundtrip(&encode_http_request(&self.host, &body))?;
            postcard::from_bytes(&body).map_err(|e| OrbitError::Network(e.to_string()))
        }

        fn get(&self, path: &str) -> Result<Vec<u8>, OrbitError> {
            self.roundtrip(&encode_http_get(&self.host, path))
        }

        fn get_many(&self, paths: &[String]) -> Vec<Result<Vec<u8>, OrbitError>> {
            match self.raw(&encode_http_gets(&self.host, paths)) {
                Ok(raw) => decode_http_responses(&raw, paths.len()),
                Err(e) => paths.iter().map(|_| Err(OrbitError::Network(e.to_string()))).collect(),
            }
        }

        fn set_active(&self, active: bool) {
            // Soft dormancy stops background circuit building while the app
            // is idle; it resumes instantly on the next connect.
            let _guard = self.rt.enter();
            self.client.set_dormant(if active { DormantMode::Normal } else { DormantMode::Soft });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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
    fn loopback_only() {
        assert!(LoopbackTransport::new("http://127.0.0.1:8080").is_ok());
        assert!(LoopbackTransport::new("http://example.com").is_err());
    }
}
