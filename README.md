<div align="center">
  <img src="assets/f18droid-installer-logo.svg" width="96" alt="F18droid logo">
  <h1>F18droid</h1>
  <p><strong>Run iOS on Android, powered by iDroid.</strong></p>
  <p>
    <a href="https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0"><img src="https://img.shields.io/badge/release-v0.4.0-blue" alt="Release v0.4.0"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="License GPL-3.0"></a>
  </p>
  <p><a href="README.md">English</a> | <a href="README.zh-CN.md">简体中文</a></p>
</div>

## Overview

F18droid is an experimental project based on [tiann/iDroid](https://github.com/tiann/iDroid) that aims to run an iOS Guest environment on ARM64 Android devices. It is under active development, and not every device or feature is compatible yet.

The current Guest targets are **iPhone 14 (`iPhone14,7` / D27, default)** and **iPhone 16 Pro (`iPhone17,1` / D93)**, using iOS 18.6.2 (22G100) / Darwin 24.6.0. F18droid contains no Apple firmware, IPSW, or system images; users prepare firmware separately under their own legal and Apple terms.

<p align="center">
  <img src="assets/screenshots/d93-home-0.4.0.png" width="290" alt="F18droid 0.4.0 D93 Home screen with Dynamic Island">
  <br>
  <sub>F18droid 0.4.0 on the D93 (iPhone 16 Pro) profile — real device screenshot, resized.</sub>
</p>

## Current Release

**F18droid 0.4.0** is the current public release. It is built from the audited R118.6 display-system baseline and keeps the existing Preview signing identity so existing Preview installs can upgrade in place.

| Item | Value |
| --- | --- |
| Version / versionCode | `0.4.0` / `1522` |
| Git tag | [`v0.4.0`](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0) |
| Release commit | `93ada4eb5a576da8913e787548cd2598c87be790` |
| APK | `F18droid-0.4.0.apk` (29,207,244 bytes) |
| APK SHA-256 | `191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18` |

- [Download APK](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/F18droid-0.4.0.apk)
- [SHA256SUMS](https://github.com/FollowVocal/F18droid/releases/download/v0.4.0/SHA256SUMS)
- [Release notes](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0)
- [Installation guide](docs/INSTALL.md)
- [Full changelog](CHANGELOG.md)

Older Releases and tags remain available on [GitHub Releases](https://github.com/FollowVocal/F18droid/releases). Archived 1506, 1507, and 1521 assets are preserved separately; they are not deleted or replaced by 0.4.0.

## Key Features

### Display

- iOS Guest display on Android, including the D93 (iPhone 16 Pro) display profile.
- Real Android `DisplayCutout` detection, camera-window classification, and fallback to stock geometry for invalid cutout data.
- Dynamic Island geometry tuning, status-bar avoidance, and runtime cutout refresh when display modes change.
- Native SystemAperture standby and compact states (full Live Activities lifecycle is not claimed).
- SpringBoard lock-screen preference protection during updates.

### Camera and Imaging

- Camera capture and video recording paths, including camera enable/disable control.
- D93 camera controls for 0.5× ultra-wide, 1×/2×, and a 5× telephoto compatibility shortcut.
- Live Photo capture and metering integration.
- HEIF/HEIC bridge, EXIF injection, and photo metadata synchronization with the Android media store.

> Maturity note: these camera and imaging paths were developed and partially validated on D93 between 0.3.0 and 0.4.0. The 0.4.0 device smoke test covered camera launch and the top flash control only; it does not claim full capture, Live Photo, HEIF/HEIC, or video regression. See [docs/CAMERA.md](docs/CAMERA.md).

### Graphics

- Reims VGPU and Metal2Vulkan in the GPU host path.
- GLES2/GLES3 compatibility work in the GPU host path.
- Mesa Turnip/Freedreno driver integration in the default GPU build, alongside the Android system Vulkan driver.

> Turnip is packaged, but **full hardware compatibility on Adreno 840 is NOT VERIFIED**. GPU support remains device- and driver-dependent; there is no broad compatibility guarantee. See [docs/GPU.md](docs/GPU.md).

### System

- Wi-Fi link/SSID/IPv4 synchronization with the Android host.
- Storage analysis and cleanup preview, sparse/duplicate-file detection, and historical log management.
- SpringBoard configuration protection and Preview in-place upgrade continuity.

> Cellular network and Bluetooth adaptation are not complete and are not presented as supported features.

## Device Compatibility

| Target | Status | Notes |
| --- | --- | --- |
| D93 / iPhone 16 Pro (`iPhone17,1`) | **Verified — baseline display only** | Real-device D93 portrait display, Dynamic Island, status-bar avoidance, and 1521 → 1522 in-place upgrade were verified. Overall feature coverage is **Partially verified**. |
| D27 / iPhone 14 (`iPhone14,7`, default) | **Not verified** | Independent 0.4.0 D27 device acceptance was not completed. D93 results are not generalised to D27. |
| Other Android devices and GPUs | **Not verified** | The 0.4.0 smoke test used one OPPO PLJ110 / Android 17 device; this is not a compatibility list. |

Status labels: **Verified**, **Partially verified**, **Experimental**, **Not verified**. Unverified features and orientations are tracked in [docs/DEVICE-COMPATIBILITY.md](docs/DEVICE-COMPATIBILITY.md) rather than treated as confirmed bugs.

## Installation

1. Download `F18droid-0.4.0.apk` and `SHA256SUMS` from the [v0.4.0 Release](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0), then verify the APK's SHA-256.
2. Install over an existing Preview build with the same package (`org.f18droid.panel.preview`) and signature. **Do not uninstall the old version, clear app data, or rebuild the Guest root.**
3. On first launch, allow tens of seconds for the Guest to boot; swipe up from the bottom of the lock screen to unlock.
4. If a signature mismatch or boot failure occurs, stop and report it instead of clearing data.

**Signing:** 0.4.0 continues to use the existing Preview internal test certificate (`preview-test.jks`; SHA-256 `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f`; DN contains `NOT FOR RELEASE`). It is **not a Google Play production signing certificate**. Install APKs only from this repository's Releases.

See [docs/INSTALL.md](docs/INSTALL.md) for upgrade, rollback, and troubleshooting notes.

## Known Issues

Only confirmed failures are listed below; unverified items live under Verification Coverage.

- **Persistent Navigation Bar has no visible effect when enabled.** The setting persists, but the navigation bar is not actually shown in the D93 test environment.
- **Bilibili official IJK player detail page shows a black screen.** This issue remains unresolved in 0.4.0.

See [docs/KNOWN-ISSUES.md](docs/KNOWN-ISSUES.md) for details and the separate Verification Coverage list.

## Documentation

| Document | Purpose |
| --- | --- |
| [Installation Guide](docs/INSTALL.md) | Install, verify, upgrade, and roll back |
| [Architecture](docs/ARCHITECTURE.md) | Host, Guest, kernel, GPU, and firmware boundaries |
| [Build Guide](docs/BUILD.md) | Local build prerequisites and commands |
| [Device Compatibility](docs/DEVICE-COMPATIBILITY.md) | Verified, partial, experimental, and unverified targets |
| [GPU](docs/GPU.md) | Graphics stack, drivers, and evidence limits |
| [Camera](docs/CAMERA.md) | Imaging features and verification boundaries |
| [Development](docs/DEVELOPMENT.md) | Branches, tests, and verification rules |
| [Contributing](CONTRIBUTING.md) | Contribution workflow and review expectations |
| [Changelog](CHANGELOG.md) | Release-by-release history |
| [Known Issues](docs/KNOWN-ISSUES.md) | Confirmed issues and verification coverage |
| [License](LICENSE) | Project license and third-party notices |
| [Security](SECURITY.md) | Vulnerability reporting and sensitive data |
| [Code of Conduct](CODE_OF_CONDUCT.md) | Collaboration expectations |

Project history and baseline metadata remain available in [VERSION-BASELINE.md](VERSION-BASELINE.md), [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md), and [docs/README.md](docs/README.md).

## Disclaimer

F18droid is an independent, unofficial experimental project. It is **not affiliated with, endorsed by, or sponsored by Apple, Google, OPPO, MediaTek, or the upstream tiann/iDroid authors**, and it does not claim any Apple authorization.

F18droid is based on open-source [tiann/iDroid](https://github.com/tiann/iDroid) and retains upstream copyright, license, and attribution notices. F18droid does not include Apple proprietary firmware, IPSW files, or system images; do not use it to bypass authorization, signing, or authentication. Project and third-party license terms are described in [LICENSE](LICENSE), [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md), [TRADEMARKS.md](TRADEMARKS.md), and [licenses/](licenses/).
