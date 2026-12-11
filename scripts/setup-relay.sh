#!/usr/bin/env bash
# One-command Orbit relay setup for a Debian/Ubuntu/Raspberry Pi OS machine
# (a home PC, a Raspberry Pi, or an Oracle Cloud "Always Free" Ubuntu VM).
#
#   git clone https://github.com/13syntaxerror37/orbit && cd orbit && sudo scripts/setup-relay.sh
#
# What it does:
#   * builds orbit-relay from this repo and installs it to /usr/local/bin
#   * runs it as a locked-down systemd service on 127.0.0.1 only, with all
#     output discarded (no logs) and no outbound network access
#   * installs Tor and publishes the relay as an onion service
#   * prints the http://....onion address to type into the app
# Nothing here contacts any server except Debian's package mirrors, rustup
# (if Rust is missing) and crates.io during the build.
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Run with sudo."; exit 1; }
cd "$(dirname "$0")/.."
REPO=$(pwd)
BUILD_USER=${SUDO_USER:-root}

echo "==> Installing Tor and build tools"
apt-get update -qq
apt-get install -y -qq tor build-essential curl ca-certificates >/dev/null

echo "==> Building orbit-relay (a few minutes on a Raspberry Pi)"
sudo -u "$BUILD_USER" bash -lc "
  command -v cargo >/dev/null || curl -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal
  source \$HOME/.cargo/env
  cd '$REPO' && cargo build --release -p orbit-relay
"
install -m 0755 "$REPO/target/release/orbit-relay" /usr/local/bin/orbit-relay

echo "==> Creating the service"
cat > /etc/systemd/system/orbit-relay.service <<'UNIT'
[Unit]
Description=Orbit blind relay (reachable only through Tor)
After=network.target

[Service]
ExecStart=/usr/local/bin/orbit-relay --listen 127.0.0.1:8080 --persist /var/lib/orbit-relay/relay.db
DynamicUser=yes
StateDirectory=orbit-relay
# No logs at all.
StandardOutput=null
StandardError=null
# Hardening: loopback only, no outbound internet, read-only system.
IPAddressDeny=any
IPAddressAllow=localhost
RestrictAddressFamilies=AF_INET AF_INET6
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
NoNewPrivileges=yes
MemoryMax=256M
Restart=always

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now orbit-relay

echo "==> Publishing it as a Tor onion service"
if ! grep -q "HiddenServiceDir /var/lib/tor/orbit/" /etc/tor/torrc; then
  cat >> /etc/tor/torrc <<'TORRC'

# Orbit relay
HiddenServiceDir /var/lib/tor/orbit/
HiddenServicePort 80 127.0.0.1:8080
TORRC
fi
systemctl restart tor
for _ in $(seq 1 30); do [ -f /var/lib/tor/orbit/hostname ] && break; sleep 1; done

echo
echo "Done. Type this relay address into Orbit on every phone in your circle:"
echo
echo "    http://$(cat /var/lib/tor/orbit/hostname)"
echo
echo "Keep /var/lib/tor/orbit/ backed up: it holds the onion address's private key."
