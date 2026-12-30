# Device Compatibility

F18droid does not guarantee compatibility across Android devices, SoCs, GPUs, or Guest profiles. This page separates real-device evidence from unverified areas so that a limited result is not read as broad support.

## Status labels

- **Verified:** a real-device result is recorded for the stated scope only.
- **Partially verified:** some scenarios passed on a real device, while other scenarios remain unverified or partial.
- **Experimental:** available for testing without a broad compatibility claim.
- **Not verified:** no real-device acceptance for the stated scope; do not infer a result from another device.

These labels describe evidence coverage, not a promise of support. Confirmed failures are tracked in [KNOWN-ISSUES.md](../KNOWN-ISSUES.md); unverified scenarios are tracked below.

## Profile and host matrix

| Target | Status | Verified scope and limits |
| --- | --- | --- |
| **D93 / iPhone 16 Pro** (`iPhone17,1`) | **Verified — baseline display only; overall Partially verified** | Real-device D93 portrait display, Dynamic Island geometry, status-bar avoidance, DisplayCutout handling, lock-screen preference preservation, and 1521 → 1522 in-place upgrade were verified. Landscape and the other three orientations are not verified. |
| **D27 / iPhone 14** (`iPhone14,7`, default) | **Not verified (BLOCKED)** | No independent 0.4.0 D27 device acceptance was completed. Region/notch/status-bar/orientation/touch/lock-screen evidence was not collected. D93 results are not generalised to D27. |
| **Other Android host devices** | **Not verified** | The 0.4.0 smoke test used one OPPO PLJ110 / Android 17 device. This is a test record, not a compatibility list. |
| **Other GPUs / Vulkan drivers** | **Experimental / Not verified** | Turnip artifacts are packaged, but Adreno 840 full hardware compatibility is not verified; see [GPU.md](GPU.md). |

## 0.4.0 verification coverage

| Area | State | Notes |
| --- | --- | --- |
| D93 portrait display | Verified | 1521 D93 portrait acceptance plus 1522 in-place upgrade and smoke test. |
| D93 landscape / reverse portrait / reverse landscape | Not verified | Only portrait was exercised. |
| D27 device acceptance | Not verified (BLOCKED) | Cannot be inferred from D93. |
| In-place upgrade 1521 → 1522 | Verified | Same package, Preview signature, UID, and Guest data preserved on the smoke device. |
| Persistent Navigation Bar | **FAIL** | Confirmed bug; see [KNOWN-ISSUES.md](../KNOWN-ISSUES.md). |
| Bilibili official IJK player detail page | **FAIL** | Confirmed black-screen issue remains unresolved. |
| Live Activities full lifecycle | Not verified | Standby and compact state were exercised; expand/collapse/lock-screen/landscape lifecycle is not claimed. |
| Surface size change | Not verified | Offline tests do not equal device validation. |
| Invalid cutout file fallback | Not verified on device | Covered by offline tests only; no invalid data was injected into a real Guest cutout file. |
| Lock-screen plist write-failure injection | Not verified on device | Code review and offline tests only. |
| Fit mode | Partially verified | Selection takes effect, but D93 panel dimensions make `hairlineSnap` collapse Fit and Auto geometry; Fit touch coverage was not separately exhaustively tested. |
| Multi-page swipe / Metal API / exhaustive touch coverage | Not verified | Not part of 0.4.0 acceptance. |
| Camera and imaging | Partially verified | 0.4.0 smoke covered camera launch and top flash control only; full capture, zoom, Live Photo, HEIF/HEIC, and video regression are not claimed. See [CAMERA.md](CAMERA.md). |
| Wi-Fi | Partially verified (historical) | Wi-Fi consolidation had real-device validation in the 0.2.0-alpha.1 line; 0.4.0 did not repeat a full Wi-Fi regression. |
| Cellular / Bluetooth | Not supported / not adapted | Not presented as supported features. |
| 1506 real Region comparison | Not verified (historical gap) | Real Region data from 1506 was not captured; offline fixtures are not treated as device evidence. |

## Reporting compatibility results

Include the exact F18droid version/tag, Android host model, Android version, Guest profile, and the specific scenario tested. State whether the result was on a real device or only in offline/host tests. Remove serial numbers, private logs, personal data, and credentials before posting.
