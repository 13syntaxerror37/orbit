//! Two clients talking through a real orbit-relay on localhost.
//! Run `cargo run -p orbit-relay` first, then
//! `cargo run -p orbit-core --no-default-features --example loopback_demo`.
use orbit_core::*;

fn main() -> Result<(), OrbitError> {
    let base = std::env::temp_dir().join(format!("orbit-demo-{}", std::process::id()));
    let relay = "http://127.0.0.1:8080";
    let a = OrbitClient::open(base.join("a").to_string_lossy().into(), vec![1; 32], "Alice".into(), relay.into())?;
    let b = OrbitClient::open(base.join("b").to_string_lossy().into(), vec![2; 32], "Bob".into(), relay.into())?;
    let now = 1_700_000_000_000;
    let c = a.create_circle("Family".into())?;
    b.join_circle(a.create_invite(c.clone(), 600, now)?, now)?;
    b.sync(now)?;
    println!("alice sees: {:?}", a.sync(now)?);
    b.check_in(c, "made it home".into())?;
    b.sync(now)?;
    println!("alice sees: {:?}", a.sync(now)?);
    Ok(())
}
