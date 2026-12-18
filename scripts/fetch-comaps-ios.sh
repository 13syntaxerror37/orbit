#!/usr/bin/env bash
# Fetches the prebuilt CoMaps map engine for iOS (built by the iOS workflow,
# kept on the "comaps-sdk" release) into ios/Frameworks and ios/MapData.
# Needs gh signed in. To build it yourself instead: comaps/ios/build-ios.sh out
set -euo pipefail
cd "$(dirname "$0")/.."
command -v sha256sum >/dev/null || { sha256sum() { shasum -a 256 "$@"; }; export -f sha256sum; }
KEY=$(comaps/ios/key.sh)
tmp=$(mktemp -d)
gh release download comaps-sdk -p "comaps-ios-$KEY.zip" -D "$tmp"
rm -rf ios/Frameworks/OrbitMapKit.xcframework ios/MapData
mkdir -p ios/Frameworks ios/MapData
unzip -q "$tmp/comaps-ios-$KEY.zip" -d "$tmp/x"
mv "$tmp/x/OrbitMapKit.xcframework" ios/Frameworks/
mv "$tmp/x/CoMapsData" "$tmp/x"/shaders_metal-*.metallib ios/MapData/
rm -rf "$tmp"
echo "CoMaps $KEY ready"
