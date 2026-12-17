//! Orbit core: consent-based, end-to-end encrypted location sharing for
//! families and friends, routed over Tor. Shared by the Android and iOS apps
//! through UniFFI-generated Kotlin/Swift bindings.

pub mod client;
pub mod crash;
pub mod crypto;
pub mod error;
pub mod geo;
pub mod model;
pub mod protocol;
pub mod scheduler;
mod tiles;
pub mod transport;
pub mod trips;
mod updates;
pub mod wire;

pub use client::OrbitClient;
pub use crash::{AccelSample, CrashIncident, CrashPhase, CrashTick, MemberCrash};
pub use error::OrbitError;
pub use model::*;
pub use trips::{Trip, TripPoint};
pub use updates::UpdateInfo;
pub use scheduler::{policy_for, Accuracy, DeviceContext, LocationPolicy};

#[cfg(feature = "ffi")]
uniffi::setup_scaffolding!("orbit");

/// Distance helper exported to the apps (e.g. "2.3 km away").
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn distance_m(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    geo::haversine_m(lat1, lon1, lat2, lon2)
}

/// Cleans up a relay address typed or pasted on the setup screen and returns
/// the canonical `http://<56 chars>.onion[:port]` form, or `None` if it isn't
/// a usable relay. Tolerates what phone keyboards and copy/paste do: spaces
/// and line breaks anywhere, capital letters, a missing or doubled `http://`
/// (the field starts pre-filled with it), `https://`, and a trailing slash.
/// Local test relays (127.0.0.1, localhost, 10.0.2.2 with a port) are allowed.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn normalize_relay_address(input: String) -> Option<String> {
    let mut s: String = input
        .chars()
        // Drop spaces, line breaks and anything non-ASCII (zero-width
        // characters, non-breaking spaces, smart quotes) that a copy can carry.
        .filter(|c| c.is_ascii() && !c.is_ascii_whitespace() && !c.is_ascii_control())
        .collect::<String>()
        .to_ascii_lowercase();
    loop {
        if let Some(rest) = s.strip_prefix("http://").or_else(|| s.strip_prefix("https://")) {
            s = rest.to_string();
        } else {
            break;
        }
    }
    // Pasted text often carries extras around the address: backticks or
    // quotes from a chat app, a whole setup link, a sentence. If there's an
    // onion address anywhere in it, use that.
    if let Some(found) = find_onion(&s) {
        return Some(found);
    }
    let s = s.trim_end_matches('/');
    let (host, port) = match s.rsplit_once(':') {
        Some((h, p)) => (h, Some(p)),
        None => (s, None),
    };
    if let Some(p) = port {
        if p.is_empty() || p.len() > 5 || !p.bytes().all(|b| b.is_ascii_digit()) || p.parse::<u32>().ok()? > 65535 {
            return None;
        }
    }
    let is_onion = host
        .strip_suffix(".onion")
        .map(|id| id.len() == 56 && id.bytes().all(|b| matches!(b, b'a'..=b'z' | b'2'..=b'7')))
        .unwrap_or(false);
    let is_local = matches!(host, "127.0.0.1" | "localhost" | "10.0.2.2") && port.is_some();
    if !(is_onion || is_local) {
        return None;
    }
    Some(match port {
        Some(p) => format!("http://{host}:{p}"),
        None => format!("http://{host}"),
    })
}

/// First `<56 base32 chars>.onion[:port]` inside `s` (already lower-case).
fn find_onion(s: &str) -> Option<String> {
    let b = s.as_bytes();
    let mut from = 0;
    while let Some(i) = s[from..].find(".onion").map(|i| i + from) {
        from = i + 6;
        if i < 56 {
            continue;
        }
        let id = &b[i - 56..i];
        let starts_clean = i == 56 || !matches!(b[i - 57], b'a'..=b'z' | b'2'..=b'7');
        if !starts_clean || !id.iter().all(|c| matches!(c, b'a'..=b'z' | b'2'..=b'7')) {
            continue;
        }
        let host = &s[i - 56..i + 6];
        let rest = &s[i + 6..];
        let port: String = rest.strip_prefix(':').map(|r| r.chars().take_while(|c| c.is_ascii_digit()).collect()).unwrap_or_default();
        if !rest.starts_with(':') {
            return Some(format!("http://{host}"));
        }
        return match port.parse::<u32>() {
            Ok(p) if (1..=65535).contains(&p) && port.len() <= 5 => Some(format!("http://{host}:{p}")),
            _ => None, // a port that can't be right: don't guess
        };
    }
    None
}

/// Web page that turns a tap into "open Orbit with this relay". The relay
/// address goes after `#`, which browsers never send to the web server.
pub const RELAY_LINK_PAGE: &str = "https://13syntaxerror37.github.io/orbit/join/";

/// The tappable setup link for a relay, to send to friends.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn relay_link(relay: String) -> Option<String> {
    let r = normalize_relay_address(relay)?;
    Some(format!("{RELAY_LINK_PAGE}#{}", r.trim_start_matches("http://")))
}

/// The relay inside a setup link: `orbit://relay/<address>` (what the web
/// page opens) or the web page link itself. `None` for anything else.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn relay_from_link(link: String) -> Option<String> {
    let l = link.trim();
    let addr = if let Some(rest) = l.strip_prefix("orbit://relay/") {
        rest
    } else if let Some(rest) = l.strip_prefix(RELAY_LINK_PAGE) {
        rest.trim_start_matches('#')
    } else {
        return None;
    };
    normalize_relay_address(addr.split(['?', '#']).next().unwrap_or("").to_string())
}

#[cfg(test)]
mod relay_link_tests {
    use super::*;
    const ONION: &str = "a6llzyrscy2usmc7gwzemncamspqg5ky5kfiyrl3fptewvujhqtxjqyd.onion";

    #[test]
    fn round_trip() {
        let link = relay_link(format!("http://{ONION}")).unwrap();
        assert_eq!(link, format!("https://13syntaxerror37.github.io/orbit/join/#{ONION}"));
        assert_eq!(relay_from_link(link), Some(format!("http://{ONION}")));
        assert_eq!(relay_from_link(format!("orbit://relay/{ONION}")), Some(format!("http://{ONION}")));
        assert_eq!(relay_from_link(format!("orbit://relay/{ONION}/")), Some(format!("http://{ONION}")));
        assert_eq!(relay_from_link("orbit://relay/10.0.2.2:8080".into()), Some("http://10.0.2.2:8080".into()));
    }

    #[test]
    fn pasted_forms_of_the_real_address() {
        // john's paste from the chat, and everything a phone might add to it.
        let want = Some(format!("http://{ONION}"));
        for input in [
            format!("http://{ONION}"),
            format!("http://{ONION} "),
            format!("http://{ONION}\n"),
            format!(" http://{ONION}\t"),
            format!("http://http://{ONION}"),
            format!("`http://{ONION}`"),
            format!("http://`http://{ONION}`"),
            format!("\"http://{ONION}\""),
            format!("http://{ONION}."),
            format!("http://\u{200B}{ONION}"),
            format!("https://13syntaxerror37.github.io/orbit/join/#{ONION}"),
            format!("http://https://13syntaxerror37.github.io/orbit/join/#{ONION}"),
            format!("Relay: http://{ONION} (Orbit)"),
            format!("HTTP://{}", ONION.to_uppercase()),
        ] {
            assert_eq!(normalize_relay_address(input.clone()), want, "{input:?}");
        }
        assert_eq!(normalize_relay_address(format!("`http://{ONION}:8080`")), Some(format!("http://{ONION}:8080")));
        // Still rejects near misses.
        assert_eq!(normalize_relay_address(format!("http://x{ONION}")), None);
        assert_eq!(normalize_relay_address(format!("http://{}", &ONION[1..])), None);
    }

    #[test]
    fn rejects_other_links() {
        assert_eq!(relay_from_link("orbit://relay/example.com".into()), None);
        assert_eq!(relay_from_link("https://evil.example/join/#x.onion".into()), None);
        assert_eq!(relay_from_link("orbit1:abc".into()), None);
    }
}

#[cfg(test)]
mod relay_address_tests {
    use super::normalize_relay_address as n;
    const ID: &str = "ooyurdmiihupqm6d3hn5alvlmoqqght7gp4axl4wyx7jr67yal5ndoad";

    #[test]
    fn accepts_what_phones_produce() {
        let want = Some(format!("http://{ID}.onion"));
        assert_eq!(n(format!("http://{ID}.onion")), want);
        assert_eq!(n(format!("http://http://{ID}.onion")), want, "pasted into the pre-filled field");
        assert_eq!(n(format!("Http://{}.onion", ID.to_uppercase())), want, "autocapitalised");
        assert_eq!(n(format!("  http://{ID}.onion/ \n")), want, "trailing slash, spaces, newline");
        assert_eq!(n(format!("{ID}.onion")), want, "no scheme");
        assert_eq!(n(format!("https://{ID}.onion")), want);
        assert_eq!(n(format!("http://{}\u{200B}{}.onion", &ID[..20], &ID[20..])), want, "zero-width space");
        assert_eq!(n(format!("http://{}  {}.onion", &ID[..20], &ID[20..])), want, "line-wrapped copy");
        assert_eq!(n(format!("http://{ID}.onion:80")), Some(format!("http://{ID}.onion:80")));
        assert_eq!(n("http://10.0.2.2:8080/".into()), Some("http://10.0.2.2:8080".into()));
    }

    #[test]
    fn rejects_bad_addresses() {
        assert_eq!(n("http://".into()), None);
        assert_eq!(n(format!("http://{}.onion", &ID[..55])), None, "one char short");
        assert_eq!(n(format!("http://{}1.onion", &ID[..55])), None, "1 is not base32");
        assert_eq!(n("http://example.com".into()), None);
        assert_eq!(n("http://127.0.0.1".into()), None, "local needs a port");
        assert_eq!(n(format!("http://{ID}.onion:99999")), None);
        assert_eq!(n(format!("http://{ID}.onion/v1/sync")), Some(format!("http://{ID}.onion")), "a path is dropped");
    }
}

/// The local emergency number for a country (ISO 3166 code such as "US").
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn emergency_number(country_iso: String) -> String {
    crash::emergency_number_for(&country_iso).to_string()
}
