# F18droid

**Experimental compatibility layer for running iOS environments on ARM64 Android devices.**

F18droid is an unofficial, early-stage alpha research fork based on the open-source
[tiann/iDroid](https://github.com/tiann/iDroid) project (GPL-3.0-or-later). It is not
affiliated with, sponsored by, or endorsed by Apple, Google, or the upstream iDroid
authors.

This repository is the public **source** repository for the `v0.1.0-alpha.1` source
candidate. `main` is synchronised to the frozen **R116.8 / build 1196** source baseline
(public source tag `v0.1.0-alpha.1-r116.8`). It is a source release only: **no public APK
is provided here**, and there are no APK assets, GitHub Releases or release binaries in
this repository.

## Current status

- **Stage:** Early closed-alpha / source-preview. Expect instability, incomplete
  compatibility and fast-moving changes.
- **Fixed baseline:** R116.8 / build 1196 (frozen source baseline; public source tag
  `v0.1.0-alpha.1-r116.8`). Main application, kernel, GPU host, GPU patch series,
  libadrenotools/linkernsbypass and third-party GPU source snapshots are included.
  The retained public tags `r116.5` and `v0.1.0-alpha.1` are unchanged.
- **R116.8 GPU Compatibility Update (since R116.5 / 1171):** GPU initialization state
  machine with automatic failure fallback; Vulkan Adapter (`libidroid_vulkan.so`,
  `--adapt`, selectable explicitly and also reached through the normal failure fallback
  path); PeerWatcher for immediate guest disconnect detection and cleanup; Shader
  Translator `SEMANTICS_VERSION` **2473**; 16-bit storage capability compatibility
  (#3061); CommandBuffer handler block lifetime fix (#3445); GPU PCI ID adaptation
  (#3658); permanent pipeline-failure cache (#3663); #2772 A+B sampler / vertex-stride
  compatibility; kernel build-configuration verification with fixed
  `SWAP_PACE_EXPERIMENT=1` and `SWAP_DIAG_DETAIL=0`; FPS overlay and desktop settings
  entry fix retained from R116.5. The complete R116.5 GPU fixes (#1989, #2413, #2495,
  #2768, #2840 and cache semantics 2470) remain included.
- **Verified scope:** One owner-operated test device family (OPPO PMX110, Android 17)
  has F18droid device evidence. R116.8 candidates 1193, 1194 and 1195 were reported
  normal. Candidate 1196 was tested through a data-preserving 1195 → 1196 in-place
  install, and the owner reported that after an ordinary restart no obvious flicker was
  seen. An earlier 1196 test had an intermittent flicker report; **the root cause has not
  been determined and this is not a claim that the issue is fully resolved**. There is
  **no direct 1171 → 1196 real-device upgrade record**; 1171 → 1196 compatibility is a
  static analysis result only.
- **Not yet fully verified:** fresh install from scratch, cold-start timing on a clean
  device, direct 1171 → 1196 in-place upgrade, other Android versions / GPU vendors,
  low-version Vulkan conversion paths, some PeerWatcher real-device scenarios, Metal2Vulkan
  host tests with toolchain differences or unresolved failures, and broad application
  compatibility are **not** fully validated. PanVK is not officially integrated. Wallpaper
  and Extended Range work remain deferred. Do not treat any unlisted device or feature as
  supported. See [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md) and
  [`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md).
- **No Apple firmware or system images:** This repository contains no Apple proprietary
  firmware, IPSW, system image, or Apple binaries. Firmware is not bundled in source or
  in any build produced from this repository; any runtime download is governed by
  Apple's own terms.
- **Source-preparation verification:** `scripts/gpu-sources.sh reims-vgpu metal2vulkan`
  reproduces the R116.8 GPU source snapshots file-for-file from the pinned upstream
  commits and the public patch series; `libadrenotools` and its `linkernsbypass`
  submodule are vendored in full under `third_party/libadrenotools/`. This is a
  source-consistency check, not a claim of bit-for-bit reproducible builds across
  toolchains.

## What is in this repository

| Path | Contents |
| --- | --- |
| `app/` | Android app (Java/JNI, resources, manifest, F18droid identity configs) |
| `kernel/` | `ikernel` user-mode Darwin compatibility kernel and fixed Swap build config |
| `tools/fwprep/` | Go firmware preparation and panel tools |
| `gpu/` | GPU host, GPU patch series under `gpu/patches/`, Vulkan Adapter, PeerWatcher, bundle support and GPU docs |
| `guest/` | Guest-side components (audio, camera, DNS, installer, clipboard) |
| `third_party/metal2vulkan/` | R116.8 metal2vulkan source snapshot (`853d7dab1`, with pinned lockfile) |
| `third_party/reims-vgpu/` | R116.8 reims-vgpu source snapshot (`06040cfa5`; upstream `abc5591f` + prepare + patches `0001`–`0042`; `vendor/qemu` at pinned submodule commit `cb715e98`) |
| `third_party/libadrenotools/` | libadrenotools snapshot (`8fae8ce25`) with its `linkernsbypass` submodule source (`aa3975893`) and license texts |
| `scripts/` | Build, test, staging and development scripts |
| `licenses/` | GPL/LGPL/BSD texts, third-party notices, Rust/Go license inventories and trademarks |
| `docs/` | Architecture, build, source mapping, GPU support matrix, third-party rights and upstream reference docs |
| `site/` | Upstream iDroid website source retained for attribution; **not deployed** by this repository |

The actual GPU changes are present in **both** forms: the applied source snapshots under
`third_party/` and the patch series under `gpu/patches/metal2vulkan/` (58 patches) and
`gpu/patches/reims-vgpu/` (prepare step + 42 numbered patches). The default R116.8
preparation recipe is in `gpu/r116.8-series.conf`. See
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
`libadrenotools` and `linkernsbypass` are provided under **BSD-2-Clause**. See
[`LICENSE`](LICENSE), [`TRADEMARKS.md`](TRADEMARKS.md),
[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) and [`licenses/`](licenses/) for full
notices. Nothing in this repository imposes additional restrictions on rights granted by
the GPL/LGPL/BSD licenses to recipients of the corresponding source.

F18droid is an independent name and uses its own AI-generated anime-style application
icon and boot artwork. Upstream iDroid names, logos and reserved pictures remain the
upstream project's marks; see [`TRADEMARKS.md`](TRADEMARKS.md) and
[`docs/THIRD-PARTY-RIGHTS.md`](docs/THIRD-PARTY-RIGHTS.md).

## No public APK

This repository does not host APK downloads or APK release artifacts. Closed-alpha test
builds are distributed separately only under explicit owner authorization. The R116.8 /
1196 candidate APK is not published or uploaded by this source synchronization. If an APK
is ever distributed, the corresponding source and license obligations remain governed by
the GPL/LGPL/BSD terms.

---

- [中文说明 / Chinese README](README.zh-CN.md)
