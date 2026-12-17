#!/usr/bin/env bash
# version.json for the in-app updater: scripts/version-json.sh <apk> <version code>
set -euo pipefail
printf '{"version_code":%d,"version_name":"0.1.%d","apk":"%s","size":%d,"sha256":"%s"}\n' \
  "$2" "$2" "$(basename "$1")" "$(wc -c < "$1")" "$(sha256sum "$1" | cut -c1-64)"
