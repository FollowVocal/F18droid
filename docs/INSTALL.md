# Installation Guide

This guide covers F18droid **0.4.0** (versionCode `1522`). Read [KNOWN-ISSUES.md](../KNOWN-ISSUES.md) and [DEVICE-COMPATIBILITY.md](DEVICE-COMPATIBILITY.md) before installing.

## Before you start

- **Package:** `org.f18droid.panel.preview`
- **Guest profiles:** iPhone 14 (`iPhone14,7` / D27, default) and iPhone 16 Pro (`iPhone17,1` / D93), fixed to iOS 18.6.2 (22G100) / Darwin 24.6.0.
- **Host requirement:** ARM64 Android device. Only one OPPO PLJ110 / Android 17 device is recorded for the 0.4.0 smoke test; other devices are not verified.
- **Firmware:** F18droid does not include Apple firmware, IPSW files, or system images. Prepare the Guest environment separately under your own legal and Apple terms.
- **Signing:** 0.4.0 uses the existing Preview internal test certificate, not a Google Play production certificate. Install APKs only from the official [F18droid Releases](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0).

## Download and verify

Download these files from the [v0.4.0 Release](https://github.com/FollowVocal/F18droid/releases/tag/v0.4.0):

- `F18droid-0.4.0.apk` (29,207,244 bytes)
- `SHA256SUMS`

Verify the APK checksum on macOS or Linux:

```sh
shasum -a 256 F18droid-0.4.0.apk
# Expected: 191cef45a8ba6281123a3bd5497cf54329f0e77d04d7cbb9df1453b3f8a17c18
```

The signing certificate SHA-256 is `f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f` (DN contains `NOT FOR RELEASE`).

## Upgrade in place

0.4.0 supports in-place upgrades from earlier installs with the same package and Preview signature. **Do not uninstall the old version, clear app data, or rebuild the Guest root.**

1. Confirm the old package is `org.f18droid.panel.preview` and note its versionCode and UID.
2. Install over the existing app:

```sh
adb install -r F18droid-0.4.0.apk
```

3. Check that installation reports `Success`, then verify version and signature continuity:

```sh
adb shell dumpsys package org.f18droid.panel.preview | grep -E 'versionCode|versionName|appId|signatures'
```

Expected values include `versionCode=1522`, `versionName=0.4.0`, and the same `appId` and signature digest as the previous Preview build.

4. Launch F18droid and allow tens of seconds for the Guest to boot. A lock screen may appear; swipe up from the bottom to unlock.

## First launch

- The first Guest boot can take 30–60 seconds.
- If the device stays on the boot animation, wait before taking action; do not uninstall or clear data.
- If a signature mismatch (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) occurs, stop and report it. Do not uninstall the old version to bypass the error.

## Rollback

Keep old installs and Guest data intact. Archived 1506 assets remain the historical rollback baseline; they are not deleted or overwritten. Do not downgrade by uninstalling or clearing data. Ask in the issue tracker before attempting a downgrade, and include the current version, package state, and reason.

## Troubleshooting

- **Signature mismatch:** confirm the APK certificate SHA-256 matches the Preview certificate listed above and that the installed build uses the same Preview signing identity.
- **Downgrade error:** 0.4.0 has versionCode 1522, higher than 0.3.x Preview builds. Downgrading from a higher experimental version requires separate guidance; do not clear data on your own.
- **Display mode differences:** Native and Pixel-perfect modes may letterbox and do not aim to align the Dynamic Island with the physical camera cutout. They should still fall back correctly and keep basic interaction working.
- **Known issues:** Persistent Navigation Bar has no visible effect when enabled; the Bilibili official IJK player detail page shows a black screen. See [KNOWN-ISSUES.md](../KNOWN-ISSUES.md).
