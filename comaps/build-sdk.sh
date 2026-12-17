#!/usr/bin/env bash
# Builds the CoMaps Android SDK (the offline OpenStreetMap engine Orbit's map
# uses) as an .aar, with Orbit's small JNI addition from comaps/patch.
#   comaps/build-sdk.sh <abi> <out.aar>     abi: arm64 | arm32 | x86_64
# Needs: JDK 21, Android SDK + NDK, cmake, ninja, python3 with protobuf<3.21, Qt6 (symbol generator).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
abi="$1"; out="$(realpath -m "$2")"
commit="$(cat "$here/COMMIT")"
src="${COMAPS_SRC:-$here/../build/comaps}"

if [ ! -d "$src/.git" ]; then
  mkdir -p "$src"
  git -C "$src" init -q
  git -C "$src" remote add origin https://github.com/comaps/comaps.git
fi
git -C "$src" fetch -q --depth 1 origin "$commit"
git -C "$src" checkout -q --force FETCH_HEAD
git -C "$src" submodule update --depth 1 --init --recursive --jobs=16

# Orbit's addition: viewport listener and projection for the overlay, camera helpers.
cp "$here/patch/OrbitBridge.cpp" "$src/android/sdk/src/main/cpp/app/organicmaps/sdk/"
cp "$here/patch/OrbitBridge.java" "$src/android/sdk/src/main/java/app/organicmaps/sdk/"
cml="$src/android/sdk/src/main/cpp/CMakeLists.txt"
grep -q OrbitBridge.cpp "$cml" || sed -i 's|^\(\s*\)app/organicmaps/sdk/MapManager.cpp|&\n\1app/organicmaps/sdk/OrbitBridge.cpp|' "$cml"
grep -q OrbitBridge.cpp "$cml"

cd "$src"
SKIP_MAP_DOWNLOAD=1 ./configure.sh
cd android
./gradlew --no-daemon -P"$abi" :sdk:assembleRelease
cp sdk/build/outputs/aar/sdk-release.aar "$out"
ls -l "$out"
