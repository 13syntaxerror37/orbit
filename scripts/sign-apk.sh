#!/usr/bin/env bash
# Re-sign APKs with Orbit's permanent key: scripts/sign-apk.sh <apk>...
# The key is kept encrypted on the "signing-key" release (made once by the
# "Create signing key" workflow) and only the ORBIT_SIGNING_PASSWORD secret
# opens it. A missing key is an error: signing with any other key would leave
# every phone unable to update.
set -euo pipefail
: "${ORBIT_SIGNING_PASSWORD:?not set}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
gh release download signing-key --pattern orbit-signing.p12.enc --dir "$work" ||
  { echo "::error::No signing key yet. Run the 'Create signing key' workflow once."; exit 1; }
openssl enc -d -aes-256-cbc -pbkdf2 -iter 1000000 -md sha256 -pass env:ORBIT_SIGNING_PASSWORD \
  -in "$work/orbit-signing.p12.enc" -out "$work/key.p12" ||
  { echo "::error::ORBIT_SIGNING_PASSWORD doesn't open the signing key."; exit 1; }
signer=$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -1)
for apk in "$@"; do
  "$signer" sign --ks "$work/key.p12" --ks-type PKCS12 --ks-key-alias orbit \
    --ks-pass env:ORBIT_SIGNING_PASSWORD --key-pass env:ORBIT_SIGNING_PASSWORD "$apk"
  rm -f "$apk.idsig"
  "$signer" verify --print-certs "$apk" | grep "SHA-256 digest" | head -1
done
