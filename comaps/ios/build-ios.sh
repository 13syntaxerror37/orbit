#!/usr/bin/env bash
# Builds the CoMaps engine for iOS with Orbit's bridge (OrbitMapKit) as
# OrbitMapKit.xcframework, plus the engine's data files and Metal shaders.
#   comaps/ios/build-ios.sh <out-dir>
# Needs macOS with Xcode, cmake, ninja, python3 with protobuf<3.21, Qt (symbol generator).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$(mkdir -p "$1" && cd "$1" && pwd)"
commit="$(cat "$here/../COMMIT")"
src="${COMAPS_SRC:-$here/../../build/comaps-ios}"

if [ ! -d "$src/.git" ]; then
  mkdir -p "$src"
  git -C "$src" init -q
  git -C "$src" remote add origin https://github.com/comaps/comaps.git
fi
git -C "$src" fetch -q --depth 1 origin "$commit"
git -C "$src" checkout -q --force FETCH_HEAD
git -C "$src" submodule update --depth 1 --init --recursive --jobs=16

# Orbit's bridge, built as part of the CoMaps tree.
rm -rf "$src/orbit_ios" && mkdir -p "$src/orbit_ios"
cp "$here"/CMakeLists.txt "$here"/OrbitMapKit.h "$here"/OrbitMapKit.mm "$src/orbit_ios/"
cp "$src"/iphone/Maps/Classes/MetalContextFactory.h "$src"/iphone/Maps/Classes/MetalContextFactory.mm "$src/orbit_ios/"
grep -q orbit_ios "$src/CMakeLists.txt" || printf '\nif (PLATFORM_IPHONE)\n  add_subdirectory(orbit_ios)\nendif()\n' >> "$src/CMakeLists.txt"
python3 "$here/patch-ios.py" "$src"

cd "$src"
SKIP_MAP_DOWNLOAD=1 ./configure.sh

lib_for() { # lib_for <sdk> <build-dir>: one static library with the engine and the bridge
  local sdk=$1 b=$2
  cmake -S . -B "$b" -G Ninja -DCMAKE_SYSTEM_NAME=iOS -DCMAKE_OSX_SYSROOT="$sdk" -DCMAKE_OSX_ARCHITECTURES=arm64 \
    -DCMAKE_OSX_DEPLOYMENT_TARGET=17.0 -DCMAKE_BUILD_TYPE=Release -DSKIP_TESTS=ON -DSKIP_TOOLS=ON -DSKIP_QT_GUI=ON \
    -DCMAKE_UNITY_BUILD=ON -DUSE_CCACHE=ON
  cmake --build "$b" --target orbit_map_kit -- -k 0  # report every compile error at once
  find "$b" -name '*.a' > "$b/libs.txt"
  libtool -static -o "$b/libOrbitMapKit.a" $(cat "$b/libs.txt") 2>&1 | grep -v "has no symbols" || true
}
lib_for iphonesimulator build-ios-sim
lib_for iphoneos build-ios-dev

hdr="$out/headers"
rm -rf "$hdr" "$out/OrbitMapKit.xcframework" && mkdir -p "$hdr"
cp orbit_ios/OrbitMapKit.h "$hdr/"
printf 'module OrbitMapKit {\n  header "OrbitMapKit.h"\n  export *\n}\n' > "$hdr/module.modulemap"
xcodebuild -create-xcframework \
  -library build-ios-dev/libOrbitMapKit.a -headers "$hdr" \
  -library build-ios-sim/libOrbitMapKit.a -headers "$hdr" \
  -output "$out/OrbitMapKit.xcframework"

# Metal shaders: CoMaps loads shaders_metal.metallib from the app bundle.
for sdk in iphoneos iphonesimulator; do
  mkdir -p "build-metal-$sdk"
  for f in libs/shaders/Metal/*.metal; do
    xcrun -sdk $sdk metal -c -ffast-math -O3 -I libs/shaders/Metal "$f" -o "build-metal-$sdk/$(basename "$f" .metal).air"
  done
  xcrun -sdk $sdk metallib "build-metal-$sdk"/*.air -o "$out/shaders_metal-$sdk.metallib"
done

# Data files: the same set the Android SDK packs as assets.
data="$out/CoMapsData"
rm -rf "$data" && mkdir -p "$data"
( cd android/sdk/src/main/assets && for f in *; do cp -RL "$f" "$data/"; done )
du -sh "$out"/* 
