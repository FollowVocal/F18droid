# F18droid

**Experimental compatibility layer for running iOS environments on ARM64 Android devices.**

F18droid is an unofficial, early-stage alpha research fork based on the open-source
[tiann/iDroid](https://github.com/tiann/iDroid) project (GPL-3.0-or-later). It is not
affiliated with, sponsored by, or endorsed by Apple, Google, or the upstream iDroid
authors.

This repository is the public **source** repository for the `v0.1.0-alpha.1` source
candidate, corresponding to the owner-verified **R114 / 378** stable baseline. It is a
source release only: **no public APK is provided here**, and there are no APK assets or
release binaries in this repository.

## Current status

- **Stage:** Early closed-alpha / source-preview. Expect instability, incomplete
  compatibility and fast-moving changes.
- **Fixed baseline:** R114 / 378 (`F18droid v0.1.0 Alpha 1` source candidate). Main
  application, kernel, GPU patches and third-party GPU source snapshots are included.
- **Verified scope:** On one owner-operated test device (OPPO PMX110, Android 17), the
  R114/378 build reached the iOS Home Screen, Settings and Safari start page with the
  GPU rendering path enabled. R114/378 was accepted by the owner as the core rendering
  baseline.
- **Not yet fully verified:** Fresh install from scratch, cold-start timing on a clean
  device, other Android versions / GPU vendors, and broad application compatibility are
  **not** fully validated. Do not treat any unlisted device or feature as supported.
- **No Apple firmware or system images:** This repository contains no Apple proprietary
  firmware, IPSW, system image, or Apple binaries. Firmware is not bundled in source or
  in any build produced from this repository; any runtime download is governed by
  Apple's own terms.
- **Source-preparation verification (R115.1):** `scripts/gpu-sources.sh reims-vgpu
  metal2vulkan` was statically verified from a fresh public clone to reproduce the R114
  GPU source snapshots, including the exact reims-vgpu patch subset/diagnostic delta and
  the pinned metal2vulkan `Cargo.lock`. No full clean-host APK build or bit-for-bit
  reproducible build has been verified in this round.

## What is in this repository

| Path | Contents |
| --- | --- |
| `app/` | Android app (Java/JNI, resources, manifest, F18droid identity configs) |
| `kernel/` | `ikernel` user-mode Darwin compatibility kernel |
| `tools/fwprep/` | Go firmware preparation and panel tools |
| `gpu/` | GPU host, GPU patch series under `gpu/patches/`, bundle support and GPU docs |
| `guest/` | Guest-side components (audio, camera, DNS, installer, clipboard) |
| `third_party/metal2vulkan/` | R114 metal2vulkan source snapshot (`9eefd45`, with lockfile) |
| `third_party/reims-vgpu/` | exact R114 reims-vgpu source snapshot (`abc5591f` + R114 patch subset and diagnostic delta; see [`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)) |
| `scripts/` | Build, test, staging and development scripts |
| `licenses/` | GPL/LGPL texts, third-party notices, Rust/Go license inventories and trademarks |
| `docs/` | Architecture, build, source mapping, third-party rights and upstream reference docs |
| `site/` | Upstream iDroid website source retained for attribution; **not deployed** by this repository |

The actual GPU changes are present in **both** forms: the applied source snapshots under
`third_party/` and the patch series under `gpu/patches/metal2vulkan/` (48 patches) and
`gpu/patches/reims-vgpu/` (prepare step + numbered patches, with exact R114 subset noted in `SOURCE-MAPPING.md`). The default R114 preparation recipe is in `gpu/r114-series.conf`. See [`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)
for exact commit and patch correspondence.

## Build and development

- Build instructions: [`BUILDING.md`](BUILDING.md)
- Architecture overview: [`docs/F18DROID-ARCHITECTURE.md`](docs/F18DROID-ARCHITECTURE.md)
- Source/commit mapping: [`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)
- Public modifications vs R114 baseline: [`MODIFICATIONS.md`](MODIFICATIONS.md)
- Known issues and verified limits: [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md)
- Third-party rights and licenses: [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md),
  [`docs/THIRD-PARTY-RIGHTS.md`](docs/THIRD-PARTY-RIGHTS.md), [`licenses/`](licenses/)
- Contributing and branch policy: [`CONTRIBUTING.md`](CONTRIBUTING.md)
- Bug reports: [`.github/ISSUE_TEMPLATE/bug_report.yml`](.github/ISSUE_TEMPLATE/bug_report.yml)

Development uses `dev` or feature branches; experimental patches belong on
`experiment/*` branches. Stable `main` should remain aligned with an accepted baseline.
Signing keys, keystores, local paths, device identifiers and personal logs must never be
committed.

## Licensing and trademarks

F18droid is free software, licensed under **GNU GPL v3.0 or later** (`GPL-3.0-or-later`),
retaining upstream copyright notices and license texts. `metal2vulkan` and `reims-vgpu`
are provided under **GPL-2.0-or-later OR LGPL-3.0-or-later** at the recipient's choice.
See [`LICENSE`](LICENSE), [`TRADEMARKS.md`](TRADEMARKS.md),
[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) and [`licenses/`](licenses/) for full
notices. Nothing in this repository imposes additional restrictions on rights granted by
the GPL/LGPL to recipients of the corresponding source.

F18droid is an independent name and uses its own AI-generated anime-style application
icon and boot artwork. Upstream iDroid names, logos and reserved pictures remain the
upstream project's marks; see [`TRADEMARKS.md`](TRADEMARKS.md) and
[`docs/THIRD-PARTY-RIGHTS.md`](docs/THIRD-PARTY-RIGHTS.md).

## No public APK

This repository does not host APK downloads or APK release artifacts. Closed-alpha test
builds are distributed separately only under explicit owner authorization. If an APK is
ever distributed, the corresponding source and license obligations remain governed by
the GPL/LGPL terms.

---

- [中文说明 / Chinese README](README.zh-CN.md)