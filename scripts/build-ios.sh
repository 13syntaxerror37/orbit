#!/usr/bin/env bash
# Builds OrbitCore.xcframework (device + simulator) and the Swift bindings.
# Run on macOS with Xcode. Needs:
#   rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios
set -euo pipefail
cd "$(dirname "$0")/.."
export IPHONEOS_DEPLOYMENT_TARGET=17.0
# ORBIT_IOS_SIM_ONLY=1 (CI's simulator test): only the Apple silicon
# simulator, the one slice that test runs, about three times quicker.
if [ "${ORBIT_IOS_SIM_ONLY:-}" = 1 ]; then TARGETS=aarch64-apple-ios-sim
else TARGETS="aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios"; fi
for t in $TARGETS; do
  cargo build --release -p orbit-core --target "$t"
done
cargo build -p orbit-core   # host build for binding generation
GEN=ios/Generated; HDR=target/ios-headers
rm -rf "$GEN" "$HDR" ios/Frameworks/OrbitCore.xcframework
mkdir -p "$GEN" "$HDR" ios/Frameworks target/ios-sim
cargo run -q -p uniffi-bindgen -- generate --library target/debug/liborbit_core.dylib \
  --language swift --no-format --out-dir "$GEN"
mv "$GEN"/orbitFFI.h "$HDR"/
mv "$GEN"/orbitFFI.modulemap "$HDR"/module.modulemap
if [ "${ORBIT_IOS_SIM_ONLY:-}" = 1 ]; then
  xcodebuild -create-xcframework \
    -library target/aarch64-apple-ios-sim/release/liborbit_core.a -headers "$HDR" \
    -output ios/Frameworks/OrbitCore.xcframework
else
  lipo -create target/aarch64-apple-ios-sim/release/liborbit_core.a target/x86_64-apple-ios/release/liborbit_core.a \
    -output target/ios-sim/liborbit_core.a
  xcodebuild -create-xcframework \
    -library target/aarch64-apple-ios/release/liborbit_core.a -headers "$HDR" \
    -library target/ios-sim/liborbit_core.a -headers "$HDR" \
    -output ios/Frameworks/OrbitCore.xcframework
fi
echo "Done. cd ios && xcodegen && open Orbit.xcodeproj"
