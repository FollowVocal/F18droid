# F18droid

**Experimental compatibility layer for running iOS environments on ARM64 Android devices.**

F18droid is an unofficial, early-stage alpha research fork based on the open-source
[tiann/iDroid](https://github.com/tiann/iDroid) project (GPL-3.0-or-later). It is not
affiliated with, sponsored by, or endorsed by Apple, Google, or the upstream iDroid
authors.

This repository is the public **source** repository for the `v0.1.0-alpha.1` source
candidate. `main` is synchronised to the frozen **R116.5 / build 1171** source baseline
(public source tag `r116.5`). It is a source release only: **no public APK is provided
here**, and there are no APK assets, GitHub Releases or release binaries in this
repository.

## Current status

- **Stage:** Early closed-alpha / source-preview. Expect instability, incomplete
  compatibility and fast-moving changes.
- **Fixed baseline:** R116.5 / build 1171 (frozen source baseline; public source tag
  `r116.5`). Main application, kernel, GPU host, GPU patch series and third-party GPU
  source snapshots are included.
- **Changes since the R114 / 378 public source:** FPS overlay and the settings shortcut
  entry fix from R116.2; GPU host Surface Block release retry (#1989); metal2vulkan
  threadgroup pointer PHI handling (#2413) and command waiter milestones (#2495);
  reims-vgpu metallib wrapper handling without `MDSZ` (#2768) and viewport transform
  selector support (#2840); shader cache semantics version **2470**.
- **Verified scope:** One owner-operated test device (OPPO PMX110, Android 17) has
  F18droid device evidence. R114 / 378 was accepted as the core rendering baseline.
  On R116.5 / 1171, an in-place upgrade from R116.2-B / 386 preserved existing Guest
  data, loaded the updated GPU bundle, wrote shader cache version 2470 and booted to
  the Home Screen; the owner manually confirmed the Home Screen, previous splash
  observation, FPS overlay, desktop settings entry and basic interaction.
- **Not yet fully verified:** Fresh install from scratch, cold-start timing on a clean
  device, other Android versions / GPU vendors, the dedicated runtime paths for several
  GPU fixes, and broad application compatibility are **not** fully validated. Do not
  treat any unlisted device or feature as supported. See
  [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md) and [`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md).
- **No Apple firmware or system images:** This repository contains no Apple proprietary
  firmware, IPSW, system image, or Apple binaries. Firmware is not bundled in source or
  in any build produced from this repository; any runtime download is governed by
  Apple's own terms.
- **Source-preparation verification:** `scripts/gpu-sources.sh reims-vgpu metal2vulkan`
  reproduces the R116.5 GPU source snapshots file-for-file from the pinned upstream
  commits and the public patch series. `R116.5-F` also records a clean build consistency
  check from the public source tree; this is a source-consistency check, not a claim of
  bit-for-bit reproducible builds across toolchains.

## What is in this repository

| Path | Contents |
| --- | --- |
| `app/` | Android app (Java/JNI, resources, manifest, F18droid identity configs) |
| `kernel/` | `ikernel` user-mode Darwin compatibility kernel |
| `tools/fwprep/` | Go firmware preparation and panel tools |
| `gpu/` | GPU host, GPU patch series under `gpu/patches/`, bundle support and GPU docs |
| `guest/` | Guest-side components (audio, camera, DNS, installer, clipboard) |
| `third_party/metal2vulkan/` | R116.5 metal2vulkan source snapshot (`a1ab39e5d`, with pinned lockfile) |
| `third_party/reims-vgpu/` | R116.5 reims-vgpu source snapshot (`f009ca7`; upstream `abc5591f` + prepare + patches `0001`–`0030`; `vendor/qemu` content at pinned submodule commit `cb715e98`) |
| `scripts/` | Build, test, staging and development scripts |
| `licenses/` | GPL/LGPL texts, third-party notices, Rust/Go license inventories and trademarks |
| `docs/` | Architecture, build, source mapping, GPU support matrix, third-party rights and upstream reference docs |
| `site/` | Upstream iDroid website source retained for attribution; **not deployed** by this repository |

The actual GPU changes are present in **both** forms: the applied source snapshots under
`third_party/` and the patch series under `gpu/patches/metal2vulkan/` (52 patches) and
`gpu/patches/reims-vgpu/` (prepare step + 30 numbered patches). The default R116.5
preparation recipe is in `gpu/r116.5-series.conf`. See
[`SOURCE-MAPPING.md`](SOURCE-MAPPING.md) for exact commit and patch correspondence.

## Build and development

- Build instructions: [`BUILDING.md`](BUILDING.md)
- Architecture overview: [`docs/F18DROID-ARCHITECTURE.md`](docs/F18DROID-ARCHITECTURE.md)
- Source/commit mapping: [`SOURCE-MAPPING.md`](SOURCE-MAPPING.md)
- Public modifications vs baseline: [`MODIFICATIONS.md`](MODIFICATIONS.md)
- Changelog: [`CHANGELOG.md`](CHANGELOG.md)
- GPU support matrix: [`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md)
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