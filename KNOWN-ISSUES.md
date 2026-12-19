# Known Issues — F18droid v0.1.0 Alpha 1 (R116.5 / build 1171 source)

This is an early alpha source candidate. The list below separates verified facts from
known limits and unverified areas. See [`docs/GPU-SUPPORT-MATRIX.md`](docs/GPU-SUPPORT-MATRIX.md)
for the GPU support boundaries.

## Verified scope (not a general compatibility claim)

- **One verified device family/configuration:** OPPO PMX110 on Android 17. Earlier
  R114 / 378 owner validation confirmed the iOS Home Screen, Settings and Safari start
  page with the GPU rendering path enabled, and accepted R114 as the stable rendering
  baseline.
- **R116.5 / build 1171 upgrade evidence:** on the same device class, an in-place
  upgrade from R116.2-B / 386 to R116.5 / 1171 succeeded: existing Guest data was
  retained, the updated GPU bundle was mapped, shader cache version 2470 was written and
  SpringBoard reached the Home Screen. The project owner manually confirmed the Home
  Screen, the previously observed splash behaviour, the FPS overlay, the desktop settings
  entry and basic interaction.
- **In-place upgrade evidence only:** fresh installation on a clean device and first-run
  firmware preparation have not been fully accepted on this baseline. The older
  R115.3 → R1171 path has static compatibility evidence only, not an independent real
  device overwrite record.
- **No broad test matrix:** other Android versions, other SoCs/GPUs, other OEM skins,
  multi-user / multi-instance use and clean cold-start timing have not been fully
  accepted.

## Not yet verified (do not assume support)

- Fresh installation on a clean device, including first-run firmware preparation and
  first boot.
- Cold-start timing and first-boot stability on a clean device.
- Devices other than the verified OPPO PMX110 / Android 17 configuration, including
  Qualcomm Adreno, other ARM Mali variants, MediaTek, Samsung Xclipse and PowerVR.
- Wide application compatibility, background behaviour, long-run stability, thermal and
  memory pressure.
- Android versions below the upstream requirements; the GPU host is intended for Android
  11+ and the general app baseline follows the upstream project requirements.
- Any feature or device not explicitly listed as verified above.
- Turnip / libadrenotools alternate-driver builds: these are optional upstream targets
  listed in `gpu/sources.lock`, but they were **not** included in the R116.5 APK and are
  not validated here.

## GPU / rendering / startup limits in R116.5

- **#1989 Surface Block release** and **#2495 Command Waiter** have build and partial
  runtime evidence only; full lifecycle, refusal/late-release, concurrency and
  leak/UAF stress validation remains pending. Do not treat them as fully device-verified.
- **#2413 Threadgroup Pointer PHI**, **#2768 Metallib Wrapper** and **#2840 Viewport
  Transform Selector** have offline/unit coverage, but their dedicated real workload
  paths were not triggered on the device. Their presence in the build is not proof that
  every affected app scenario is fixed.
- The full R116.5 regression suite retains pre-existing baseline failures unrelated to
  this update (including eight `metal2vulkan --lib` tests, `api_signatures` table drift
  and the `one_path` source guard). The `reims-vgpu` `bundle_exit_check` target also
  fails on the stable baseline. These checks are not reported as passing and must not
  be silently removed or weakened.
- Test device Vulkan Validation Layers were not available for device-side validation;
  offline SPIR-V/pipeline checks and driver/pixel evidence are used instead. An offline
  validation pass is not a claim of device-side Validation Layer coverage.
- The GPU path depends on the device Vulkan driver meeting metal2vulkan's feature floor.
  Devices below the floor may fall back to CPU rendering or fail to start the GPU host.
- The GPU stack is a work-in-progress paravirtual Metal path (`reims-vgpu` +
  `metal2vulkan`); driver-specific failures, shader translation gaps, swapchain/display
  synchronization issues and app-specific rendering artefacts remain possible.
- Shader cache semantics version **2470** is unique to this baseline to avoid collisions
  with older experimental shader caches. The first launch after upgrading may spend time
  recompiling shaders; older experimental cache directories may not be reusable.
- R116.5 does **not** include the First-Alpha experimental implementation, the R116.1
  wallpaper/splash experiments, historical Swap Pace / Deferred Release experiments or
  unmerged GPU experimental patches. Wallpaper and splash special investigations remain
  open and were not re-opened by this source sync.
- Boot time on the verified device is still long; first-boot and clean-start timings are
  not claimed and should not be generalized.

## Source / packaging notes

- The repository contains **no APK**, no firmware and no Apple system image. No public
  APK download or GitHub Release is provided.
- `third_party/metal2vulkan/` is the R116.5 tree `a1ab39e5d`, reconstructed by upstream
  `ea3ae5c` + patches `0001`–`0052` + pinned `Cargo.lock`.
- `third_party/reims-vgpu/` is the R116.5 tree `f009ca7`: upstream `abc5591f` + prepare +
  patches `0001`–`0030` + pinned `Cargo.lock`; `vendor/qemu` content is at submodule
  commit `cb715e98`. `gpu/r116.5-series.conf` and `scripts/gpu-sources.sh` select this
  recipe.
- Re-applying patches to a newer upstream commit is not guaranteed to apply cleanly
  without review.
- `third_party/metal2vulkan/Cargo.lock` is included even though upstream ignores
  `Cargo.lock`; it records the R116.5 dependency resolution and is not a claim that
  future `cargo update` runs are forbidden.
- The public-source build check is a source-consistency check, not a full reproducible
  build certification or a replacement for the owner-verified closed-alpha APK.

## Legal / rights notes

See `docs/THIRD-PARTY-RIGHTS.md` and `THIRD-PARTY-NOTICES.md`. In particular:

- The app icon and boot artwork (6 PNG files) are stated by the owner to be AI-generated;
  exact generation tool/terms and whether any third-party input was used are not recorded
  in this repository and should be documented by the owner if needed.
- Upstream iDroid names/pictures are reserved by upstream `TRADEMARKS.md`. The guest
  installer build path uses `assets/f18droid-installer-logo.svg`; upstream website source
  under `site/` and the generated upstream web SVGs under `assets/` are retained for
  attribution/reference and are not deployed or used as F18droid branding.
- Historical activation/compatibility code inherited from upstream is retained as part of
  the baseline and is not modified by this source release. GPL does not resolve separate
  third-party/Apple terms or legal restrictions; see `docs/THIRD-PARTY-RIGHTS.md`.
- AI-generated or upstream materials do not imply any endorsement by Apple, Google or the
  upstream iDroid project.