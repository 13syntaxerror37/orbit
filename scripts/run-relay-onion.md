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
The repo must be public, because the VM downloads it.

1. Sign up at https://www.oracle.com/cloud/free/ and pick a home region near you. You can't change it later.
   Oracle asks for a card to verify you; Always Free resources aren't charged.
2. In the console: **Compute → Instances → Create instance**.
   * **Image:** Canonical Ubuntu 24.04. **Shape:** Ampere `VM.Standard.A1.Flex` with 1 OCPU and 6 GB, which is well within the free allowance.
     If A1 capacity is unavailable, `VM.Standard.E2.1.Micro` (AMD, always free) also works.
   * **Networking:** leave the defaults. No ports need opening, because Tor connects outward.
     The VCN does need outbound internet. If you made the VCN yourself, check
     **Networking → Virtual cloud networks → your VCN → Gateways** for an Internet Gateway and that the
     subnet's route table sends `0.0.0.0/0` to it (both are free). Without that, setup fails at `git clone`.
   * **SSH keys:** let it generate a key pair and download the private key.
   * **Show advanced options → Management → Paste cloud-init script:** paste all of
     [`oracle-cloud-init.yaml`](oracle-cloud-init.yaml).
3. Click **Create**, then wait about 15 minutes while it compiles the relay.
4. Get the address: `ssh -i <downloaded-key> ubuntu@<public-ip>`. The login message shows
   `Orbit relay address: http://….onion`. Enter that in the app on every phone.
   Without SSH, open the instance → **OS Management → Console history → View current history**
   and look for the same line near the end.

Oracle can reclaim Always Free VMs that stay idle (very low CPU) for 7 days, and a relay is mostly idle.
To avoid that, upgrade the account to Pay As You Go. Always Free resources still cost nothing after that, but set a budget alert anyway.
If the VM is ever reclaimed, the onion address changes, so back up `/var/lib/tor/orbit/` (it holds the onion key) with
`sudo tar czf orbit-onion-key.tgz /var/lib/tor/orbit` and keep the file somewhere private.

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
