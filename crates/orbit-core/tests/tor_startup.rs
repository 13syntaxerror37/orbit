//! Regression test: opening a client with an onion relay used to panic
//! (no rustls crypto provider). Needs no network: Tor bootstraps on demand.
#![cfg(feature = "tor")]

#[test]
fn open_with_onion_relay_does_not_panic() {
    let dir = std::env::temp_dir().join(format!("orbit-open-{}", std::process::id()));
    let c = orbit_core::OrbitClient::open(dir.to_string_lossy().into(), vec![3; 32], "T".into(), "http://REPLACE_WITH_YOUR_RELAY.onion".into()).unwrap();
    assert_eq!(c.my_id().len(), 64);
}
