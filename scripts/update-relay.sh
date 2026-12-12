#!/usr/bin/env bash
# Pulls the latest Orbit code and, if anything changed, re-runs setup-relay.sh
# (rebuild + reinstall + restart). Run weekly by orbit-relay-update.timer.
# The onion service key in /var/lib/tor/orbit/ is untouched, so the relay
# address stays the same.
set -euo pipefail
cd "$(dirname "$0")/.."
OWNER=$(stat -c %U .)
before=$(git rev-parse HEAD)
sudo -u "$OWNER" git pull --ff-only --quiet
after=$(git rev-parse HEAD)
if [ "$before" != "$after" ] || [ "${1:-}" = "--force" ]; then
  SUDO_USER=$OWNER bash scripts/setup-relay.sh
fi
