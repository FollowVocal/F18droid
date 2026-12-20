# Public Repository Modifications and Source Layout

This document summarizes the sanitized public source state relative to the upstream
[`tiann/iDroid`](https://github.com/tiann/iDroid) and the frozen R116.8 / build 1196
baseline (private source commit `c1efcb69aae21eb9757e16f3c4f14cfa2e88161c`). It replaces
the R116.5 / 1171 modification summary for `main`; historical details remain in git
history and `CHANGELOG.md`.

## 1. Public repository identity and history

- GitHub repository: `FollowVocal/F18droid`, forked from `tiann/iDroid`; fork
  relationship retained (not detached).
- Public synchronization branch: `r116.8-public-source`; after verification, `main` is
  fast-forwarded to the same commit. New tag: `v0.1.0-alpha.1-r116.8`.
- Public sync commit uses the public GitHub noreply identity
  (`FollowVocal <FollowVocal@users.noreply.github.com>`), matching the existing public
  repository convention. Existing public commits are not rewritten.
- No private local commit history, internal reports, APK files, screenshots, logs or
  device evidence are imported. Public source tree is derived from the frozen source
  baseline and sanitized for public distribution.

## 2. F18droid app identity (retained and updated)

- Project/app name: `F18droid`.
- Standalone template: `org.f18droid.panel` (`app/standalone.properties`, versionCode
  **1196**, versionName `0.1.0-alpha.1`, `CHANGE_ME` signing placeholders, anime icon).
- Preview identity template: `org.f18droid.panel.preview`
  (`app/preview.properties`, versionCode **1196**, versionName
  `0.1.0-alpha.1-preview-r116.8e`; source-only template, no signing secrets).
- Internal Java/JNI namespace remains `dev.idroid.panel`; Android `applicationId` is
  substituted at build time by `scripts/build-apk.sh`.
- Upstream GPL-3.0-or-later LICENSE and trademark notices retained; F18droid name and
  AI-generated anime icon/boot artwork used. Upstream `site/` and logos remain for
  attribution and are not deployed.

## 3. R116.8 GPU integration (relative to R116.5 / 1171)

- **GPU initialization state machine and fallback:** `GpuInitPolicy.java` + `Gpu.java`
  isolate initialization attempts/sessions, close failed sockets, try configured driver/
  floor sequence and fallback to Vulkan Adapter when normal initialization fails.
- **Vulkan Adapter:** `gpu/host/vulkan_adapt.c/.h`, `vulkan_adapt_fns.inc`,
  `vulkan_shim.c`; produces `libidroid_vulkan.so`; `--adapt` / `gpu-adapt` marker.
  Explicit opt-in and normal failure-fallback path both exist (not manual-only).
- **PeerWatcher:** `gpu/host/peer_watch.hpp`; epoll `peer-watch` thread detects Guest
  hang-up/disconnect and wakes blocked operations for cleanup; polling fallback.
- **Rendering/translator fixes:** Shader Translator `SEMANTICS_VERSION = 2473`; #3061
  optional `storageBuffer16BitAccess`; #3663 permanent pipeline-failure cache; #2772
  A+B sampler/vertex-stride combination and Lavapipe tests; reims-vgpu #3445
  CommandBuffer handler block lifetime.
- **Kernel/IOKit:** #3658 GPU PCI ID adaptation; kernel build configuration consistency
  check with fixed `SWAP_PACE_EXPERIMENT=1`, `SWAP_DIAG_DETAIL=0`; `scripts/build.sh`
  uses `build/kernel-android` and writes verified manifest; `scripts/build-apk.sh`
  verifies it.
- **Retained R116.5 fixes:** #1989 Surface Block release; #2413 threadgroup pointer PHI;
  #2495 command waiter; #2768 metallib wrapper; #2840 viewport transform selector;
  cache semantics 2470 behavior now carried into 2473; FPS overlay; desktop settings
  shortcut entry.
- **Third-party GPU source:** `third_party/metal2vulkan` (`853d7dab1`),
  `third_party/reims-vgpu` (`06040cfa5` + unchanged `vendor/qemu` at `cb715e98`), and
  `third_party/libadrenotools` (`8fae8ce25`) with materialized `linkernsbypass`
  (`aa3975893`).

No new GPU features or upstream patches beyond the frozen R116.8 baseline were
introduced for this public synchronization. The public patch series files for R116.6–
R116.8 are generated from those frozen commits with sanitized author metadata.

## 4. Public sanitization changes

- `app/standalone.properties` uses `CHANGE_ME` signing placeholders and no private
  paths. `app/preview.properties` contains only public-safe identity fields.
- Gradle/application build scripts use `app/standalone.properties` (or a local ignored
  properties copy) rather than private absolute paths.
- `scripts/gpu-sources.sh` and `gpu/r116.8-series.conf` use upstream GitHub URLs and
  public-safe pinned lockfiles; no local workspace paths are required.
- `scripts/build-gpu.sh` includes vendored `gpu/host/vulkan_adapt.c` and
  `gpu/host/vulkan_shim.c` without private build paths; source is self-contained.
- New patch files use sanitized author identity and contain no private email/hostnames.
- Root GitHub Actions workflows that could auto-build/publish APKs or use credentials were
  removed in R114 and remain absent; no release workflow was added.
- Third-party `LICENSE` files are preserved in place; `licenses/libadrenotools/` and
  `licenses/linkernsbypass/` add clean license copies; `licenses/RUST-CRATES.md` reflects
  the updated pinned `Cargo.lock` crate versions.
- No APK, binary evidence, internal test logs/screenshots, private workspace config,
  keystore, credential, token, device serial or personal email is added.
- `site/` (upstream iDroid website) and upstream `assets/idroid-*.svg` remain only as
  historical attribution/reference material and are not built/deployed as APK assets by
  the F18droid build. No Apple firmware/system image is included.

## 5. Build and source-delivery additions

- Complete corresponding source is recoverable from this repository:
  - main F18droid source tree;
  - `third_party/metal2vulkan/` + `gpu/patches/metal2vulkan/` (0001–0058) + lockfile;
  - `third_party/reims-vgpu/` + prepare + `gpu/patches/reims-vgpu/` (0001–0042) +
    lockfile + `vendor/qemu`;
  - `third_party/libadrenotools/` + materialized `lib/linkernsbypass/`;
  - `licenses/`, `scripts/`, `docs/` and build/test instructions (`BUILDING.md`).
- No empty submodule entries: `vendor/qemu` and `linkernsbypass` are materialized as
  regular files in the public snapshot.

## 6. Not changed / explicitly out of scope

- No runtime kernel/swap configuration changes beyond the frozen R116.8 build
  consistency fix.
- No wallpaper, Extended Range, PanVK integration or R116.9 work.
- No APK rebuild, re-sign, upload, GitHub Release, signing asset or binary distribution.
- No rewrite of existing public commits/tags and no force push.
