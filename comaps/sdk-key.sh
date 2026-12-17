#!/usr/bin/env bash
# Names a CoMaps SDK build: the CoMaps commit plus a hash of Orbit's patch and build script.
here="$(cd "$(dirname "$0")" && pwd)"
echo "$(cut -c1-12 "$here/COMMIT")-$(cat "$here/build-sdk.sh" "$here"/patch/* | sha256sum | cut -c1-12)"
