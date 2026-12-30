# Known Issues and Verification Coverage

This document covers **F18droid 0.4.0** (versionCode `1522`). Only reproduced failures belong in **Confirmed Issues**. Untested devices, orientations, and scenarios are listed separately under **Verification Coverage** and are not bugs.

## Confirmed issues

### 1. Persistent Navigation Bar has no visible effect when enabled

- **Status:** Confirmed failure (FAIL on D93).
- **Behavior:** Enabling Persistent Navigation Bar persists the setting, but the Android navigation bar's `InsetsSource` frame remains zero, and the panel size/padding and cutout file do not change. The setting was restored to `navigation-bar=false` after the test.
- **Version note:** 0.4.0 / 1522 changes version metadata only relative to 1521 for this area and does not fix this issue.
- **Impact:** Users cannot rely on Persistent Navigation Bar to reserve or display a persistent navigation bar in 0.4.0.

### 2. Bilibili official IJK player detail page shows a black screen

- **Status:** Unresolved in 0.4.0.
- **Behavior:** Opening the detail page with Bilibili's official IJK player can result in a black video area instead of rendered playback.
- **Version note:** The Bilibili IJK/XPC playback path is not included in the 0.4.0 fix scope. This is a confirmed issue, not merely an unverified feature.

## Verification coverage

The following items are **not confirmed bugs**. They are unverified, partially verified, or outside the 0.4.0 acceptance scope. See [DEVICE-COMPATIBILITY.md](DEVICE-COMPATIBILITY.md) for the full matrix.

| Item | Coverage state | Notes |
| --- | --- | --- |
| D93 landscape, reverse portrait, reverse landscape | Not verified | D93 acceptance covered portrait only. |
| D27 / iPhone 14 independent acceptance | Not verified (BLOCKED) | No 0.4.0 D27 device acceptance; do not infer from D93. |
| Live Activities full lifecycle | Not verified | Standby and compact states were exercised; expand, collapse, lock-screen, landscape, and touch hit regions were not. |
| Surface size change on device | Not verified | Offline tests are not equivalent to device validation. |
| Invalid cutout file fallback on device | Not verified | No invalid cutout content was injected into a real Guest file; offline tests passed. |
| Lock-screen plist write-failure injection | Not verified | Code review and offline tests only. |
| Camera and imaging full regression | Partially verified | 0.4.0 smoke tested camera launch and the top flash control only; capture, zoom, Live Photo, HEIF/HEIC, and video were not fully revalidated. |
| Fit mode | Partially verified | Selection works, but D93 panel geometry collapses Fit and Auto to the same `hairlineSnap` result; Fit touch coverage is not exhaustive. |
| Multi-page swipe, Metal API specifics, exhaustive touch matrix | Not verified | Outside 0.4.0 acceptance. |
| GPU multi-device compatibility | Not verified / Experimental | Turnip is packaged, but full Adreno 840 hardware compatibility is NOT VERIFIED; other GPUs/drivers are not broadly validated. |
| Wi-Fi regression in 0.4.0 | Partially verified (historical) | Real-device validation existed in the 0.2.0-alpha.1 line; 0.4.0 did not repeat a full Wi-Fi regression. |
| 1506 real Region comparison | Not verified | Historical gap; offline fixtures were not presented as real-device evidence. |

## Not included in 0.4.0

These are scope exclusions, not confirmed bugs:

- Apple Photographic Styles and native Tone/Color palettes.
- Full Live Activities lifecycle.
- Cellular network and Bluetooth adaptation.
- Bilibili IJK/XPC fixes beyond the confirmed issue above.
- Broad GPU compatibility across Android devices.

## Reporting and log privacy

Before filing an issue, search existing [Issues](https://github.com/FollowVocal/F18droid/issues) and read this page.

- Export logs in F18droid under **Settings → Input & Logs → Export input-related logs**, or **Settings → Advanced → Share logs**, before reopening the app. Boot overwrites some logs.
- Remove device serial numbers, account details, personal paths, private photos, and credentials before attaching anything.
- **Never upload** APKs, Apple firmware/IPSW/system images, keystores, passwords, tokens, device serial numbers, or unredacted sensitive logs.
- Use the repository's Bug Report issue template.
