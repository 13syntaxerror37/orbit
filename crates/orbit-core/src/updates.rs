//! App updates (Android): is there a newer test build, and fetch it.
//!
//! Both requests go through Tor, so GitHub doesn't see who runs Orbit. The
//! download is checked against the size and SHA-256 in `version.json`. What
//! makes an update trustworthy is Android itself: it only installs one signed
//! with the same key as the installed app, and never an older version.

use std::io::Write;

use serde::Deserialize;
use sha2::{Digest, Sha256};

use crate::crypto::hex;
use crate::error::OrbitError;
use crate::transport::Transport;

/// Where CI publishes the current build (see .github/workflows/android-apk.yml).
#[cfg_attr(not(feature = "tor"), allow(dead_code))]
pub(crate) const RELEASE_HOST: &str = "github.com";
#[cfg_attr(not(feature = "tor"), allow(dead_code))]
pub(crate) const RELEASE_PATH: &str = "/13syntaxerror37/orbit/releases/download/test-build/";

const MANIFEST: &str = "version.json";
const MANIFEST_MAX: u64 = 16 * 1024;
const APK_MAX: u64 = 200 * 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Deserialize)]
#[cfg_attr(feature = "ffi", derive(uniffi::Record))]
pub struct UpdateInfo {
    pub version_code: u64,
    pub version_name: String,
    /// File name next to `version.json`.
    pub apk: String,
    pub size: u64,
    pub sha256: String,
}

impl UpdateInfo {
    fn valid(&self) -> bool {
        self.apk.ends_with(".apk")
            && self.apk.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_'))
            && (1..=APK_MAX).contains(&self.size)
            && self.sha256.len() == 64
            && self.sha256.bytes().all(|b| b.is_ascii_hexdigit())
    }
}

/// The published build, if it is newer than `current`.
pub(crate) fn check(t: &dyn Transport, current: u64) -> Result<Option<UpdateInfo>, OrbitError> {
    let mut raw = Vec::new();
    t.fetch_update(MANIFEST, MANIFEST_MAX, &mut raw)?;
    let info: UpdateInfo = serde_json::from_slice(&raw).map_err(|_| OrbitError::Network("unreadable version info".into()))?;
    if !info.valid() {
        return Err(OrbitError::Network("bad version info".into()));
    }
    Ok((info.version_code > current).then_some(info))
}

/// Download the APK to `path`. The file only exists there once it is complete
/// and matches its checksum; while downloading it is `path` + ".part".
pub(crate) fn download(t: &dyn Transport, info: &UpdateInfo, path: &str) -> Result<(), OrbitError> {
    if !info.valid() {
        return Err(OrbitError::Invalid("bad version info".into()));
    }
    let part = format!("{path}.part");
    let result = (|| {
        let mut out = Hashing { file: std::fs::File::create(&part)?, hash: Sha256::new() };
        let n = t.fetch_update(&info.apk, info.size, &mut out)?;
        out.file.sync_all()?;
        if n != info.size || hex(&out.hash.finalize()) != info.sha256.to_ascii_lowercase() {
            return Err(OrbitError::Network("the download was damaged, please try again".into()));
        }
        Ok(std::fs::rename(&part, path)?)
    })();
    if result.is_err() {
        let _ = std::fs::remove_file(&part);
    }
    result
}

struct Hashing {
    file: std::fs::File,
    hash: Sha256,
}

impl Write for Hashing {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        let n = self.file.write(buf)?;
        self.hash.update(&buf[..n]);
        Ok(n)
    }
    fn flush(&mut self) -> std::io::Result<()> {
        self.file.flush()
    }
}

/// The parts of an HTTP response head a download needs.
#[derive(Debug, PartialEq)]
pub(crate) struct Head {
    pub status: u16,
    pub len: Option<u64>,
    pub location: Option<String>,
}

/// `None` until the whole head has arrived; also returns where the body starts.
pub(crate) fn parse_head(buf: &[u8]) -> Option<Result<(Head, usize), OrbitError>> {
    let split = buf.windows(4).position(|w| w == b"\r\n\r\n")?;
    let bad = || OrbitError::Network("malformed response".into());
    let Ok(text) = std::str::from_utf8(&buf[..split]) else { return Some(Err(bad())) };
    let mut lines = text.split("\r\n");
    let Some(status) = lines.next().and_then(|l| l.split_whitespace().nth(1)).and_then(|s| s.parse().ok()) else { return Some(Err(bad())) };
    let mut head = Head { status, len: None, location: None };
    for l in lines {
        let Some((k, v)) = l.split_once(':') else { continue };
        match k.trim().to_ascii_lowercase().as_str() {
            "content-length" => head.len = v.trim().parse().ok(),
            "location" => head.location = Some(v.trim().to_string()),
            _ => {}
        }
    }
    Some(Ok((head, split + 4)))
}

/// Split a redirect target into host and path. Only https on GitHub's own
/// hosts is followed (release files live on githubusercontent.com).
#[cfg_attr(not(feature = "tor"), allow(dead_code))]
pub(crate) fn github_url(url: &str) -> Result<(String, String), OrbitError> {
    let refused = || OrbitError::Network("the update server sent an unexpected redirect".into());
    let rest = url.strip_prefix("https://").ok_or_else(refused)?;
    let (host, path) = rest.split_once('/').ok_or_else(refused)?;
    let ok = host == RELEASE_HOST || host.strip_suffix(".githubusercontent.com").is_some_and(|h| !h.is_empty() && h.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.')));
    if !ok || !path.bytes().all(|b| b.is_ascii_graphic()) {
        return Err(refused());
    }
    Ok((host.to_string(), format!("/{path}")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::wire::{SyncRequest, SyncResponse};

    struct Fake {
        manifest: String,
        apk: Vec<u8>,
    }
    impl Transport for Fake {
        fn sync(&self, _: &SyncRequest) -> Result<SyncResponse, OrbitError> {
            Err(OrbitError::Network("unused".into()))
        }
        fn fetch_update(&self, file: &str, _max: u64, out: &mut dyn Write) -> Result<u64, OrbitError> {
            let body = if file == MANIFEST { self.manifest.as_bytes() } else { &self.apk };
            out.write_all(body)?;
            Ok(body.len() as u64)
        }
    }
    fn fake(apk: &[u8], name: &str) -> Fake {
        let sha = hex(&Sha256::digest(b"new app"));
        Fake { manifest: format!(r#"{{"version_code":8,"version_name":"0.1.8","apk":"{name}","size":7,"sha256":"{sha}"}}"#), apk: apk.to_vec() }
    }

    #[test]
    fn only_newer_builds_are_offered() {
        let f = fake(b"new app", "orbit-test.apk");
        assert_eq!(check(&f, 7).unwrap().unwrap().version_code, 8);
        assert_eq!(check(&f, 8).unwrap(), None);
        assert_eq!(check(&f, 9).unwrap(), None);
        assert!(check(&fake(b"", "../../evil.apk"), 1).is_err());
    }

    #[test]
    fn damaged_download_is_refused() {
        let dir = std::env::temp_dir().join(format!("orbit-upd-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("u.apk");
        let p = path.to_str().unwrap();
        let bad = fake(b"new apq", "orbit-test.apk");
        let info = check(&bad, 1).unwrap().unwrap();
        assert!(download(&bad, &info, p).is_err());
        assert!(!path.exists() && !dir.join("u.apk.part").exists());
        download(&fake(b"new app", "orbit-test.apk"), &info, p).unwrap();
        assert_eq!(std::fs::read(&path).unwrap(), b"new app");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn heads_and_redirects() {
        assert!(parse_head(b"HTTP/1.1 200 OK\r\nContent-Le").is_none());
        let raw = b"HTTP/1.1 302 Found\r\nLocation: https://github.com/a:b\r\nContent-Length: 0\r\n\r\nrest";
        let (h, body) = parse_head(raw).unwrap().unwrap();
        assert_eq!(h, Head { status: 302, len: Some(0), location: Some("https://github.com/a:b".into()) });
        assert_eq!(&raw[body..], b"rest");
        assert!(parse_head(b"nonsense\r\n\r\n").unwrap().is_err());
        assert_eq!(github_url("https://release-assets.githubusercontent.com/x?sig=1").unwrap().1, "/x?sig=1");
        for bad in ["http://github.com/x", "https://github.com.evil.example/x", "https://evilgithubusercontent.com/x", "https://evil.example/.githubusercontent.com/x", "https://a@evil.githubusercontent.com/x"] {
            assert!(github_url(bad).is_err(), "{bad}");
        }
    }
}
