# Running the relay as a Tor onion service

The relay should only ever be reachable through Tor.

1. Build: `cargo build --release -p orbit-relay`
2. Run it on loopback (systemd unit or tmux):
   `./target/release/orbit-relay --listen 127.0.0.1:8080 --persist /var/lib/orbit/relay.db --tiles 'https://YOUR-TILE-SERVER/{z}/{x}/{y}.png'`
   `--tiles` is optional. Use a tile provider whose usage policy allows proxying, or self-host one.
   Without it the map stays blank but everything else works.
3. Install Tor (`apt install tor`) and add to `/etc/tor/torrc`:
   ```
   HiddenServiceDir /var/lib/tor/orbit/
   HiddenServicePort 80 127.0.0.1:8080
   ```
4. `systemctl restart tor`, then `cat /var/lib/tor/orbit/hostname` gives `xxxx.onion`.
5. Put `http://xxxx.onion` in `android/app/build.gradle.kts` (`RELAY`) and `ios/project.yml` (`OrbitRelay`).

Plain `http://` is intentional: Tor onion connections are already end-to-end encrypted and
authenticated by the onion address, and every payload is also E2E encrypted by the app.
A $5 VPS or a Raspberry Pi at home is enough for many families.
