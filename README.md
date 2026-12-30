<div align="center">
  <img src="assets/f18droid-installer-logo.svg" width="96" alt="F18droid logo">
  <h1>F18droid</h1>
  <p><strong>Run iOS on Android, powered by iDroid.</strong></p>
  <p>
    <a href="https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0"><img src="https://img.shields.io/badge/release-v0.4.0-blue" alt="Release v0.4.0"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="License GPL-3.0"></a>
    · <a href="README.md">English</a> | <a href="README.zh-CN.md">简体中文</a>
  </p>
</div>

## Overview

F18droid is an experimental project based on [tiann/iDroid](https://github.com/tiann/iDroid) that aims to run an iOS Guest environment on ARM64 Android devices. It is under active development, and not every device or feature is compatible yet.

Guest targets: **iPhone 14 (`iPhone14,7` / D27, default)** and **iPhone 16 Pro (`iPhone17,1` / D93)**, using iOS 18.6.2 (22G100) / Darwin 24.6.0. No Apple firmware, IPSW, or system images are included; prepare firmware separately under your own legal and Apple terms.

<p align="center">
  <img src="assets/screenshots/d93-home-0.4.0.png" width="250" alt="F18droid 0.4.0 D93 Home screen with Dynamic Island">
  <br><sub>F18droid 0.4.0 on the D93 (iPhone 16 Pro) profile — real device screenshot, resized.</sub>
</p>

## Current Release

**F18droid 0.4.0** is the current public release, built from the audited R118.6 display baseline with the existing Preview signing identity for in-place upgrades.

| Version / versionCode | Git tag | Release commit | APK | APK SHA-256 |
| --- | --- | --- | --- | --- |
| `0.4.0` / `1522` | [`v0.4.0`](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) | `93ada4eb5a576da8913e787548cd2598c87be790` | `F18droid-0.4.0.apk` (29,207,244 bytes) | `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18` |

[Download APK](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/F18droid-0.4.0.apk) · [SHA256SUMS](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/SHA256SUMS) · [Release notes](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) · [Installation guide](docs/INSTALL.md) · [Changelog](CHANGELOG.md)

Older Releases and tags remain on [GitHub Releases](https://github.com/FollowVocal/F18droid/releases). Archived 1506, 1507, and 1521 assets are preserved separately and are not deleted or replaced by 0.4.0.

## Key Features

- **Display:** iOS Guest display and D93 (iPhone 16 Pro) profile; real Android `DisplayCutout` detection with camera-window classification and invalid-data fallback; Dynamic Island geometry, status-bar avoidance, and runtime cutout refresh; native SystemAperture standby/compact states (full Live Activities lifecycle not claimed); SpringBoard lock-screen preference protection.
- **Camera and Imaging:** camera capture and video recording, camera enable/disable; D93 0.5× ultra-wide, 1×/2×, and 5× telephoto compatibility shortcut; Live Photo capture and metering; HEIF/HEIC bridge, EXIF injection, and Android media-store metadata sync. *Partially validated on D93; the 0.4.0 smoke test covered launch and the top flash control only — see [docs/CAMERA.md](docs/CAMERA.md).*
- **Graphics:** Reims VGPU and Metal2Vulkan; GLES2/GLES3 compatibility; Mesa Turnip/Freedreno integration in the default GPU build alongside the Android system Vulkan driver. **Turnip is packaged, but full hardware compatibility on Adreno 840 is NOT VERIFIED** — see [docs/GPU.md](docs/GPU.md).
- **System:** Wi-Fi link/SSID/IPv4 sync with the Android host; storage analysis, cleanup preview, sparse/duplicate-file detection, and historical log management; SpringBoard configuration protection and Preview in-place upgrade continuity. Cellular and Bluetooth adaptation are not complete and are not claimed as supported.

## Device Compatibility

| Target | Status | Notes |
| --- | --- | --- |
| D93 / iPhone 16 Pro (`iPhone17,1`) | **Verified — baseline display only**; overall **Partially verified** | Portrait display, Dynamic Island, status-bar avoidance, and 1521 → 1522 in-place upgrade verified on real D93. |
| D27 / iPhone 14 (`iPhone14,7`, default) | **Not verified** | Independent 0.4.0 D27 acceptance was not completed; D93 results are not generalised to D27. |
| Other Android devices and GPUs | **Not verified** | The 0.4.0 smoke test used one OPPO PLJ110 / Android 17 device; this is not a compatibility list. |

Unverified features and orientations are tracked in [docs/DEVICE-COMPATIBILITY.md](docs/DEVICE-COMPATIBILITY.md), not treated as confirmed bugs.

## Installation

1. Download `F18droid-0.4.0.apk` and `SHA256SUMS` from the [v0.4.0 Release](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0), then verify the APK's SHA-256.
2. Install over an existing Preview build (`org.f18droid.panel.preview`, same certificate). **Do not uninstall the old version, clear app data, or rebuild the Guest root.**
3. First launch may take tens of seconds; swipe up from the lock screen to unlock. Stop and report signature or boot failures instead of clearing data.

**Signing:** 0.4.0 uses the existing Preview internal test certificate (`preview-test.jks`; SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`; DN contains `NOT FOR RELEASE`) — **not a Google Play production signing certificate**. See [docs/INSTALL.md](docs/INSTALL.md) for upgrade, rollback, and troubleshooting.

## Known Issues

Only confirmed failures are listed here; unverified items are under Verification Coverage in [docs/KNOWN-ISSUES.md](docs/KNOWN-ISSUES.md).

- **Persistent Navigation Bar** has no visible effect when enabled (setting persists, bar is not shown; D93 FAIL).
- **Bilibili official IJK player** detail page shows a black screen; unresolved in 0.4.0.

## Documentation

[Installation](docs/INSTALL.md) · [Architecture](docs/ARCHITECTURE.md) · [Build](docs/BUILD.md) · [Device Compatibility](docs/DEVICE-COMPATIBILITY.md) · [GPU](docs/GPU.md) · [Camera](docs/CAMERA.md) · [Development](docs/DEVELOPMENT.md) · [Contributing](CONTRIBUTING.md) · [Changelog](CHANGELOG.md) · [Known Issues](docs/KNOWN-ISSUES.md) · [License](LICENSE) · [Security](SECURITY.md) · [Code of Conduct](CODE_OF_CONDUCT.md) · [Docs Index](docs/README.md) · [Version Baseline](VERSION-BASELINE.md) · [Third-Party Notices](THIRD-PARTY-NOTICES.md) · [Trademarks](TRADEMARKS.md)

## Disclaimer

F18droid is an independent, unofficial experimental project — **not affiliated with, endorsed by, or sponsored by Apple, Google, OPPO, MediaTek, or the upstream tiann/iDroid authors**, and it claims no Apple authorization. It is based on open-source [tiann/iDroid](https://github.com/tiann/iDroid) and retains upstream copyright, license, and attribution notices. No Apple proprietary firmware, IPSW, or system images are included; do not use it to bypass authorization, signing, or authentication. See [LICENSE](LICENSE), [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md), [TRADEMARKS.md](TRADEMARKS.md), and [licenses/](licenses/).
