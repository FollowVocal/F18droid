# Build Guide

This page is the current entry point for building F18droid from source. [BUILDING.md](../BUILDING.md) remains the detailed reference for pinned GPU sources, patch-series reproduction, and historical R116.8 build configuration.

## Prerequisites

- Unix-like host (macOS or Linux) with standard build tools.
- Android SDK with platform/build-tools and a compatible Android NDK (`ANDROID_HOME`, `ANDROID_NDK` / `ANDROID_NDK_HOME`).
- JDK 17.
- Go (for `tools/fwprep` and Go-based components).
- CMake 3.22+, Ninja, Python 3.
- Rust/Cargo for `metal2vulkan` / `reims-vgpu` GPU builds.
- Optional: Xcode command-line tools on macOS when rebuilding iOS Guest components.
- Your own local test keystore. **Never commit keystores, passwords, or tokens.**

## Version and signing configuration

Build identity is centralized in a properties file:

- `app/standalone.properties` — standalone template (`org.f18droid.panel`), placeholder signing values only.
- `app/preview.properties` — Preview identity (`org.f18droid.panel.preview`, 0.4.0 / 1522).

`app/standalone.properties` must not contain real secrets. Set a local keystore and password through your local environment or a private properties file that is not committed:

```sh
export SIGNING_STORE=build/local-test.keystore
export SIGNING_ALIAS=local-test
export SIGNING_STORE_PASS='...'
export SIGNING_KEY_PASS='...'
```

Local builds are for development only. They do not reproduce the official 0.4.0 Preview signing certificate, and local APKs must not be uploaded as official Release assets.

## Build steps

A typical local build:

```sh
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_NDK=/path/to/android-ndk

sh scripts/build.sh
sh scripts/build-fwprep.sh android
sh scripts/build-apk.sh
```

Build outputs are written under `build/` (ignored by Git). Use `CONF=app/preview.properties` to select the Preview identity, or override `VERSION_CODE`, `VERSION_NAME`, and `APK_NAME` through the environment.

GPU host assets and patches are documented in `gpu/README.md`, `gpu/r116.8-series.conf`, and [BUILDING.md](../BUILDING.md). `scripts/build-gpu.sh` builds the GPU host library, compile helper, and Metal bundle from the pinned snapshots under `third_party/` or prepared `work/src/` paths.

## Tests and checks

Run relevant tests before opening a pull request:

```sh
cd tools/fwprep && go test ./...
cd ../..
python3 -m unittest tests/host/test_device_profile.py tests/host/test_install_ipa_profiles.py
```

Additional host and component tests live under `tests/` and `scripts/test-*.sh`; use the script matching the area you changed. GPU patch consistency can be checked with:

```sh
scripts/test-gpu-patches.sh series
```

Report the exact commands and results. Static or host-only checks must not be described as real-device verification.

## Repository hygiene

- Do not commit `build/`, `work/`, APKs, signing keys, `local.properties`, private logs, Apple firmware, or local evidence directories.
- Keep `third_party/` and `gpu/patches/` notices intact; see [THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md) and [SOURCE-MAPPING.md](../SOURCE-MAPPING.md).
- Release publication is a maintainer-led process: APKs are attached to GitHub Releases only after review and checksum verification.
