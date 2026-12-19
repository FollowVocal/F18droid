# Changelog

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