# Hosting the relay

The relay is a small "blind mailbox". It only ever holds padded, end-to-end encrypted blobs under
random ids, it can only be reached through Tor (so it never sees anyone's IP address), it keeps no
logs, and it never contacts anything. Even a host that logs everything learns nothing useful.

## Option 1: a device you already own (recommended, free, no third party)
An old laptop/PC or a Raspberry Pi running Debian, Ubuntu or Raspberry Pi OS:

```sh
git clone https://github.com/13syntaxerror37/orbit && cd orbit && sudo scripts/setup-relay.sh
```

It prints `http://xxxx.onion`. Enter that on every phone in your circle. No port forwarding is needed:
Tor onion services work from behind a home router.

## Option 2: Oracle Cloud "Always Free"
Create an Always Free Ubuntu VM (Ampere A1, 1 OCPU / 1–2 GB is plenty), SSH in, and run the same command.
No inbound ports need to be opened. Oracle reduced this free tier in June 2026, so check the current limits.

## Optional: map tiles over Tor
Add `--tiles 'https://YOUR-TILE-SERVER/{z}/{x}/{y}.png'` to `ExecStart` in
`/etc/systemd/system/orbit-relay.service`, then run `systemctl daemon-reload && systemctl restart orbit-relay`.
Use a tile provider whose usage policy allows this, or self-host one. This option needs outbound
network access, so also remove the `IPAddressDeny`/`IPAddressAllow` lines.

## Manual setup
1. `cargo build --release -p orbit-relay`
2. Run `orbit-relay --listen 127.0.0.1:8080 --persist /var/lib/orbit/relay.db`
3. Add to `/etc/tor/torrc`:
   ```
   HiddenServiceDir /var/lib/tor/orbit/
   HiddenServicePort 80 127.0.0.1:8080
   ```
4. `systemctl restart tor`, then `cat /var/lib/tor/orbit/hostname`.
