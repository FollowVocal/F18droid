# Changelog

## R116.8 GPU Compatibility Update — build 1196 public source synchronization

Public `main` (source tag `v0.1.0-alpha.1-r116.8`) is synchronised to the frozen
R116.8 / build 1196 source baseline. This update consolidates the R116.6–R116.8 GPU
work and supersedes `r116.5` on `main`; `r116.5` and `v0.1.0-alpha.1` remain available.
No APK, GitHub Release or other binary is published by this update.

### GPU initialization, fallback and driver compatibility

- **GPU initialization state machine and automatic fallback:** `GpuInitPolicy.java` and
  `Gpu.java` model each initialization attempt with an isolated session/socket and try
  the configured driver/floor sequence, closing failed attempts before the next one.
- **Vulkan Adapter:** `gpu/host/vulkan_adapt.c`, `vulkan_adapt.h`,
  `vulkan_adapt_fns.inc` and `vulkan_shim.c` build `libidroid_vulkan.so`; `--adapt`
  exposes Vulkan 1.1/1.2 drivers to metal2vulkan as 1.3. The Adapter is available as an
  explicit opt-in (`gpu-adapt` / `--adapt`) **and** is part of the ordinary
  initialization failure fallback path; it is not "manual only". Full real-device
  validation of low-version Vulkan conversion paths is still pending.
- **PeerWatcher:** `gpu/host/peer_watch.hpp` adds an epoll thread (`peer-watch`) that
  detects guest disconnect/hang-up and wakes blocked waits for cleanup, with a polling
  fallback if the watcher thread fails.
- **GPU host diagnostics:** optional `M2V_GPU_DIAG=1` capability/initialization-failure
  diagnostics (`gpu-diag` app-private marker); no change to default logging.

### Rendering and pipeline compatibility

- **Shader Translator `SEMANTICS_VERSION = 2473`** in metal2vulkan, isolating this
  baseline's shader cache from earlier experimental versions. The first launch after
  upgrading may recompile some shaders; do not manually clear the cache.
- **#3061:** `storageBuffer16BitAccess` is optional for Adreno 6xx instead of a hard
  initialization requirement.
- **#3663:** cache permanent graphics pipeline creation failures to avoid repeated
  stalls; **#2772 A+B:** inline sampler and vertex stride compatibility experiments
  combined in the translator with Lavapipe validation tests.
- **#3445:** reims-vgpu retains command-buffer handler blocks via `_Block_copy` and
  covers handler lifetime/reentrancy in tests.
- **#3658:** kernel publishes GPU vendor-id and device-id on a virtual IOKit parent.
- The R116.5 fixes remain included: #1989 Surface Block release retry, #2413
  threadgroup pointer PHI, #2495 command waiter milestone, #2768 metallib wrapper
  without `MDSZ`, #2840 viewport transform selector, FPS overlay and desktop settings
  entry fix.

### Kernel build configuration

- Fixed Swap macros are declared in `kernel/swap-build-config.cmake`
  (`SWAP_PACE_EXPERIMENT=1`, `SWAP_DIAG_DETAIL=0`) and compiled via target definitions
  instead of shell inheritance.
- `scripts/build.sh` builds into a dedicated `build/kernel-android` directory;
  `scripts/verify-kernel-build.py` records and verifies actual compile flags, binary
  hash, source/component provenance and installed payload; `scripts/build-apk.sh`
  refuses a mismatched kernel build manifest.

### Source and build

- `third_party/metal2vulkan/` updated to `853d7dab1b78...` (upstream `ea3ae5c` +
  patches `0001`–`0058`, pinned `Cargo.lock` SHA-256
  `fe49a80ce607c42d1c207be076f2a88dad622a4d0fc7e4edf21fe3b4dbd501fa`).
- `third_party/reims-vgpu/` updated to `06040cfa599a...` (upstream `abc5591f` +
  prepare + patches `0001`–`0042`; pinned lockfile unchanged at SHA-256
  `e7894f16e379bf7d746cc7b3ce66ccee82789b8d4e87a8e0c2c45dffc146fdbd`; vendored
  `vendor/qemu` remains at submodule commit `cb715e98`).
- Added complete `third_party/libadrenotools/` source at `8fae8ce254df...` with its
  `linkernsbypass` submodule source at `aa3975893d83...`; BSD-2-Clause license texts
  added under `licenses/libadrenotools/` and `licenses/linkernsbypass/`.
- Added sanitized patches `metal2vulkan/0053`–`0058` and `reims-vgpu/0031`–`0042`.
- Replaced `gpu/r116.5-series.conf` with `gpu/r116.8-series.conf` and updated
  `scripts/gpu-sources.sh`; source-preparation verification reproduces both R116.8
  snapshots file-for-file.
- Updated README, BUILDING, SOURCE-MAPPING, MODIFICATIONS, KNOWN-ISSUES, GPU support
  matrix, third-party/license notices, Rust crate inventory, issue templates and the
  public identity templates for R116.8 / build 1196.

### Known limits / not included in this update

- Intermittent display flicker root cause is **not confirmed**; owner reported no
  obvious recurrence after an ordinary restart, but no full resolution is claimed.
- No direct 1171 → 1196 real-device upgrade record; compatibility is static only.
- Some GPU models, low-version Vulkan conversion paths, some PeerWatcher device
  scenarios, and Metal2Vulkan host tests with toolchain differences or unresolved
  failures remain unverified/not passed. PanVK is not officially integrated.
- Wallpaper and Extended Range work remains deferred.
- No APK, signing key, internal log/screenshot, binary Release or `alpha.2` tag is
  added. The public source preview tag is `v0.1.0-alpha.1-r116.8`.

## R116.5 / build 1171 — public source synchronization

Public `main` (tag `r116.5`) is synchronised to the frozen R116.5 / build 1171 source
baseline. This is the first public source update since the R114 / 378 import.

### App and display

- Added the FPS overlay (`FpsOverlay.java`, `MainActivity.java`, `PanelView.java`,
  `DisplayLink.java`, `Ui.java`) and string resources.
- Fixed the desktop settings shortcut entry (`shortcuts_classic.xml` substitution in
  `scripts/build-apk.sh` and related app changes), including the legacy launcher path.

### GPU host and GPU libraries

- **#1989 Surface Block release**: `gpu/host/gpu-host.cpp` retries previously refused
  surface-block releases when a context closes.
- **#2413 Threadgroup Pointer PHI**: `metal2vulkan` lowers threadgroup global addresses
  on pointer PHI edges and extends regression coverage.
- **#2495 Command Waiter**: `metal2vulkan-runtime` wakes command-buffer waiters at their
  requested milestone instead of conflating scheduled and completed states.
- **#2768 Metallib Wrapper**: `reims-vgpu` sizes metallib bitcode from the wrapper when
  `MDSZ` metadata is absent.
- **#2840 Viewport Transform Selector**: `reims-vgpu` accepts the camera viewport
  transform selector in the guest bundle.
- **Shader Cache semantics version 2470** (`metal2vulkan` `a1ab39e5d`): avoids cache
  collisions with older experimental branches; the first launch after upgrading may
  recompile some shaders.

### Source and build

- `third_party/metal2vulkan/` updated to `a1ab39e5d` (upstream `ea3ae5c` + patches
  `0001`–`0052`, with pinned `Cargo.lock`).
- `third_party/reims-vgpu/` updated to `f009ca7` (upstream `abc5591f` + prepare +
  patches `0001`–`0030`; vendored `vendor/qemu` content remains at submodule commit
  `cb715e98`).
- Added patches `metal2vulkan/0049`–`0052` and `reims-vgpu/0029`–`0030`; the R116.5
  snapshot now applies the complete reims-vgpu series instead of the R114 subset.
- Replaced `gpu/r114-series.conf` with `gpu/r116.5-series.conf` and updated
  `scripts/gpu-sources.sh` to use it; removed the R114 worktree-local diagnostic delta
  from the default public recipe.
- Updated build, source-mapping, GPU support matrix, known-issues, third-party and issue
  template documentation for R116.5 / build 1171.

### Not included in this update

- R116.1 wallpaper and splash experiments.
- Historical Swap Pace and Deferred Release experiments.
- The 1169 First-Alpha experimental implementation and unmerged GPU experimental
  patches.
- No APK, GitHub Release or `alpha.2` tag is created by this update. The public source
  tag is `r116.5`; `v0.1.0-alpha.1` remains unchanged.

## R115.1 — public repository build consistency

- Added `gpu/r114-series.conf` and updated `scripts/gpu-sources.sh` so the default R114
  GPU source preparation path reproduces the exact R114 snapshots: metal2vulkan
  48 patches + pinned `third_party/metal2vulkan/Cargo.lock`; reims-vgpu upstream
  `abc5591f` + prepare + patches `0001`–`0023` + `0028` + `reims-vgpu-r114-diag.diff`.
  Historical patches `0024`–`0027` remain in `gpu/patches/reims-vgpu/` but are not
  applied by default.
- Verified source-preparation consistency from a fresh public clone (file-by-file
  comparison against R114 snapshots); no full clean-host APK build or APK change.

## v0.1.0-alpha.1 — R114/378 public source candidate

- Public source repository established as an official GitHub fork of `tiann/iDroid`
  retaining the forked-from relationship and upstream history/attribution.
- `main` points to the sanitized R114/378 full source tree (based on
  `tiann/iDroid` main at the time of import plus one public import commit).
- Includes the complete metal2vulkan R114 source snapshot and its 48-patch series, plus
  the exact R114 reims-vgpu snapshot at `abc5591f` (prepare + patches 0001–0023 + 0028 + five-file diagnostic delta; patches 0024–0027 are retained in the series but not applied in the snapshot).
- Includes GPL/LGPL texts, Go notices, Rust crate SPDX inventory, third-party rights
  notes, build guide, architecture notes and F18droid-specific issue templates.
- Public-source sanitization/adaptation: `app/standalone.properties` uses `CHANGE_ME`
  placeholders and the anime icon; installer build path uses the F18droid-owned vector
  `assets/f18droid-installer-logo.svg`; upstream logo references in `site/` and
  `assets/idroid-*.svg` are retained only as upstream reference and not deployed; root
  GitHub Actions workflows that could auto-build/publish APKs or use credentials were
  removed.
- No runtime compatibility/GPU/kernel/swap/auth/network code was changed relative to
  R114/378. No APK or release artifact is published in this repository.

## 0.367-research (versionCode 367, internal F18droid candidate)

- Project and Android app unified under the F18droid name and applicationId
  `org.f18droid.panel`; centralized identity configuration introduced.
- F18droid branding in UI, onboarding, about page, errors and zh/ja/en strings; upstream
  tiann/iDroid attribution and GPL license retained.
- Internal Intent actions made packageName-relative to avoid identity conflicts.
- Owned guest components rebuilt with iOS 18.0 deployment target; reims-graphics still
  at 27.0 for later review.
- Host tests and BootGuardTest fixed; single iOS18 profile retained with old iOS27
  profile rejected.

## 0.366-research (versionCode 366, internal candidate)

- Removed upstream update checks and iOS27 product support; independent applicationId,
  app name, signing and centralized configuration introduced.
