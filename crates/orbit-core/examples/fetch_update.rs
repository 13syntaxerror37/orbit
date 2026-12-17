//! Try the app updater for real: `cargo run -p orbit-core --example fetch_update -- <dir> [size sha256]`
//! asks GitHub over Tor for the published build and downloads it. With a size
//! and checksum it downloads orbit-test.apk without needing version.json.

fn main() {
    let dir = std::env::args().nth(1).expect("usage: fetch_update <dir>");
    // Any well-formed onion address will do; the relay is never contacted.
    let relay = "http://ooyurdmiihupqm6d3hn5alvlmoqqght7gp4axl4wyx7jr67yal5ndoad.onion";
    let c = orbit_core::OrbitClient::open(dir.clone(), vec![7; 32], "Updater".into(), relay.into()).expect("open");
    let t = std::time::Instant::now();
    let a: Vec<String> = std::env::args().skip(2).collect();
    let found = match a.as_slice() {
        [size, sha] => Ok(Some(orbit_core::UpdateInfo { version_code: 0, version_name: "?".into(), apk: "orbit-test.apk".into(), size: size.parse().expect("size"), sha256: sha.clone() })),
        _ => c.check_update(0),
    };
    match found {
        Ok(Some(info)) => {
            println!("published: {info:?} ({:?})", t.elapsed());
            c.download_update(info, format!("{dir}/update.apk")).expect("download");
            println!("downloaded and verified after {:?}", t.elapsed());
        }
        other => println!("{other:?} ({:?})", t.elapsed()),
    }
}
