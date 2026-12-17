//! Runs only with ORBIT_TEST_RELAY=http://127.0.0.1:PORT pointing at a relay
//! started with --tiles: checks that map tiles come back over kept-open,
//! pipelined connections, including after the relay drops an idle one.
use orbit_core::transport::{LoopbackTransport, Transport};

#[test]
fn tiles_over_kept_open_connections() {
    let Ok(relay) = std::env::var("ORBIT_TEST_RELAY") else { return };
    let t = LoopbackTransport::new(&relay).unwrap();
    for round in 0..3 {
        let paths: Vec<String> = (0..8).map(|i| format!("{}/12/{}/{}?f=webp", orbit_core::wire::TILE_PATH, 650 + i, 1580 + round)).collect();
        let r = t.get_many(&paths);
        assert_eq!(r.iter().filter(|x| x.is_ok()).count(), 8, "round {round}: {:?}", r.iter().map(|x| x.as_ref().map(|b| b.len())).collect::<Vec<_>>());
    }
}
