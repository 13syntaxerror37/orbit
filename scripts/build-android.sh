#!/usr/bin/env bash
# Builds liborbit_core.so for Android ABIs and generates the Kotlin bindings.
# Needs: Android NDK (ANDROID_NDK_HOME), `cargo install cargo-ndk`, and
#   rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=android/app/src/main/jniLibs
# Bindings come from a host build (unstripped, so UniFFI metadata is present).
# It has its own target folder (target/debug), so it runs alongside the
# phone builds, whose last step (the LTO link) uses a single core.
mkdir -p target
cargo build -p orbit-core > target/host-build.log 2>&1 &
HOST=$!
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -P 26 -o "$OUT" build --release -p orbit-core
wait $HOST || { cat target/host-build.log; exit 1; }
cat target/host-build.log
cargo run -q -p uniffi-bindgen -- generate --library target/debug/liborbit_core.so \
  --language kotlin --no-format --out-dir android/app/src/main/java
echo "Done. Open android/ in Android Studio, or: cd android && ./gradlew assembleRelease"
