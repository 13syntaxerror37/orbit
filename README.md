# Orbit

Private location sharing for families and friends, in the spirit of Life360 and Apple Find My.
It has a Rust core, runs on Android and iOS, routes everything over Tor, and is built to go easy on the battery.

Sharing is **mutual and opt-in**. Everyone in a circle joined it themselves with an invite, can see that they are
sharing (a persistent notification on Android, the blue location indicator on iOS, a status bar in the app), and
can pause or leave at any time. A pause shows the circle "Paused"; the app never shows a fake location and has no hidden mode.

## Features

| Feature | Inspired by | Where |
|---|---|---|
| Circles (family, friends), invite by private link/QR, leave, remove member | Life360 | `client.rs` |
| Live map of members with battery level and "last updated" | Life360, Find My, Zenly | apps |
| Places / geofences with arrive and leave alerts, evaluated **on device** | Life360 | `geo.rs` |
| Check-in ("I'm here") | Life360, Glympse | `client.rs` |
| SOS (hold to send, live high-accuracy until cancelled, works even when paused) | Life360 | `client.rs` |
| Ring a phone to find it nearby | Find My | `Ring` message |
| Last-gasp location when battery drops to 10% | Find My "Send Last Location" | `on_location` |
| On-demand live mode ("Live" button: 5 min of fast updates, the person is told) | Google Maps, Zenly | `request_live` |
| Location history, simplified (Douglas–Peucker), retention setting, one-tap delete; your own history stays on your phone | Google Timeline | `geo.rs`, `client.rs` |
| Timed pause (e.g. 1 hour) with auto-resume | Google Maps sharing | `pause_sharing` |
| Offline OpenStreetMap maps (CoMaps engine): drawn on the phone, so looking around sends nothing; map files download over Tor; dark map follows the app theme | Organic Maps / CoMaps | Android `OrbitMapView.kt`, `comaps/` (iOS still uses Tor tiles from the relay) |

## Architecture

```
 Android (Kotlin/Compose + CoMaps) iOS (SwiftUI/MapKit)
        │  UniFFI (JNA)                │  UniFFI (xcframework)
        └──────────────┬───────────────┘
                 orbit-core (Rust)
   circles · E2E crypto · geofences · battery policy · history
                       │  one HTTP request per sync
                Arti (pure-Rust Tor client)
                       │
              orbit-relay.onion  (blind mailbox server)
```

* **orbit-core** (`crates/orbit-core`): all app logic. The Kotlin and Swift shells only draw UI and pass OS location fixes in.
* **orbit-relay** (`crates/orbit-relay`): a small store-and-forward server you host yourself, reachable only as a
  Tor onion service. It stores padded ciphertext under random mailbox ids and deletes it after 7 days.
  It cannot see names, member lists, message types, IP addresses or locations.

### Security
* Each circle has a random 32-byte key. Messages are signed (Ed25519) and then encrypted (XChaCha20-Poly1305),
  and padded to fixed sizes so a check-in looks the same as a location update.
* The sender's identity sits inside the ciphertext. The relay only sees an opaque mailbox id.
* Removing someone (or someone leaving) **rotates the key**. The new key is sealed (X25519) to each remaining member's private inbox,
  so a removed member can't read anything new. This is covered by a test.
* State on the phone is encrypted with a key held in the Android Keystore or iOS Keychain (this device only,
  excluded from cloud backup).
* Invites contain the circle key and expire (24 h by default, 7 days max). Share them privately.

### Battery
* `scheduler.rs` picks GPS/Wi-Fi/cell/passive accuracy, fix interval, distance filter and **upload batching** from
  motion (iOS motion coprocessor; speed on Android), battery level, Low Power Mode, charging, and whether anyone is watching.
  When stationary the GPS is off and the app relies on OS wake-ups: iOS significant-change, visits and hardware region monitoring;
  Android passive provider and batched fused updates.
* Only significant moves are sent, and all queued messages for all circles go out in **one Tor round trip** per sync.
* Tor (Arti) bootstraps on demand, caches directory data on disk, and goes dormant when the app is backgrounded.
* Background fetch uses WorkManager (Android) and BGTaskScheduler (iOS), every 15 minutes or more, batched by the OS.
* Release profile: `opt-level="s"`, LTO, stripped. The host `.so` including Tor is about 8 MB.

## Build

Rust 1.80+.

```sh
cargo test --workspace --no-default-features   # fast, offline (no Tor/FFI)
cargo build -p orbit-core                       # with Tor + UniFFI
```

Relay: on any Debian/Ubuntu/Raspberry Pi machine (or an Oracle Cloud Always Free VM) run `sudo scripts/setup-relay.sh`. See [scripts/run-relay-onion.md](scripts/run-relay-onion.md). Then put your `http://xxxx.onion` address in
`android/app/build.gradle.kts` (`RELAY`) and `ios/project.yml` (`OrbitRelay`).

Android (needs the NDK and `cargo install cargo-ndk`). Every push to `main` is also built and tested in GitHub Actions; for releases see *Android updates* below:
```sh
scripts/build-android.sh && cd android && ./gradlew assembleDebug
```

Android updates: Orbit looks for a newer **test-build** release over Tor when you open it and installs it
when you tap Update (also under Safety → App version). Android only accepts an update signed with the same key as
the installed app, and that key is **not on GitHub**, so a stolen GitHub account can't sign an update:

1. Once, on your own PC: `scripts/new-signing-key.ps1` makes the key. Back up the key file and its password offline;
   without both, everyone has to uninstall and reinstall Orbit.
2. For each release: run the **Android test APK** workflow with "publish" ticked. It builds and tests the app and leaves
   it, unsigned, on the **test-build-candidate** release.
3. On your PC: `scripts/sign-release.ps1` shows what changed, signs that build and puts it on **test-build**.

Only sign a build you asked for: the signature vouches for whatever GitHub built. Copies installed before this key
existed have to be uninstalled once.

iOS (macOS with Xcode, `brew install xcodegen`):
```sh
scripts/build-ios.sh && cd ios && xcodegen && open Orbit.xcodeproj
```

Local development without Tor: run `cargo run -p orbit-relay` and use `http://127.0.0.1:8080`
(`http://10.0.2.2:8080` from the Android emulator). Non-onion relays are refused unless they are loopback.

## Verification status

| Item | Status |
|---|---|
| Rust core unit tests (crypto, geofence hysteresis, scheduler, HTTP codec) | ✅ passing |
| End-to-end test: 3 members, invites, places, arrive alert, pause, SOS, ring, check-in, remove + key rotation, encrypted state | ✅ passing |
| Relay unit test and live run: two clients syncing through a real `orbit-relay` over HTTP; tile proxy | ✅ verified on Linux |
| `orbit-core` builds with Arti Tor + UniFFI (debug and release) | ✅ |
| Kotlin and Swift bindings generate; every core method the apps call exists in them | ✅ |
| Actual Tor connection to an onion relay | ⚠️ not tested: the build sandbox can't reach the Tor network |
| Android app compile and run | ⚠️ not tested: no Android SDK/NDK in the build sandbox |
| iOS app compile and run | ⚠️ not tested: needs macOS + Xcode |
| Real-world battery measurements | ⚠️ not yet measured |

## Not done yet / ideas
* Push wake-ups. Today the apps sync on movement and on OS background fetch. Tor-friendly push, e.g. UnifiedPush, or APNs carrying only a "wake up" ping, would make SOS delivery to a sleeping phone faster.
* Crowd-sourced offline finding via Bluetooth, like Find My's network.
* Crash and driving reports (Life360 Driver Protect), ETA sharing.
* Multi-device identity (same person on phone and tablet), "mark as lost" mode.
* QR code scanner for invites (zxing is already a dependency on Android).

## License

MIT, see [LICENSE](LICENSE). `third_party/sysinfo` is a patched copy of the MIT-licensed sysinfo crate.
