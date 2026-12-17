# Known Issues — F18droid v0.1.0 Alpha 1 (R114 / 378 source)

This is an early alpha source candidate. The list below separates verified facts from
known limits and unverified areas.

## Verified scope (not a general compatibility claim)

- **One verified device family/configuration:** OPPO PMX110 on Android 17, using the
  owner's R114/378 test build. On that device the owner confirmed the real iOS Home
  Screen, Settings and Safari start page rendered correctly, and accepted R114 as the
  stable rendering baseline.
- **In-place upgrade evidence only:** the available R113 → R114 evidence is an in-place
  upgrade on that same device; existing Guest data was retained during validation.
- **No broad test matrix:** other Android versions, other SoCs/GPUs, other OEM skins and
  fresh-install / cold-start scenarios have not been fully accepted.

## Not yet verified (do not assume support)

- Fresh installation on a clean device, including first-run firmware preparation and
  first boot.
- Cold-start timing and first-boot stability on a clean device.
- Devices other than the verified OPPO PMX110 / Android 17 configuration, including
  Qualcomm Adreno, ARM Mali, MediaTek and PowerVR variants.
- Wide application compatibility, background behaviour, long-run stability, thermal and
  memory pressure, and multi-user / multi-instance use.
- Android versions below the upstream requirements; the GPU host is intended for Android
  11+ and the general app baseline follows the upstream project requirements.
- Any feature or device not explicitly listed as verified above.
- Turnip / libadrenotools alternate-driver builds: these are optional upstream targets
  listed in `gpu/sources.lock`, but they were **not** included in the R114 APK and are
  not validated here.

## Known GPU / rendering / startup limits

- The GPU path depends on the device Vulkan driver meeting metal2vulkan's feature floor.
  Devices below the floor may fall back to CPU rendering or fail to start the GPU host.
- The GPU stack is a work-in-progress paravirtual Metal path (`reims-vgpu` +
  `metal2vulkan`); driver-specific failures, shader translation gaps, swapchain/display
  synchronization issues and app-specific rendering artefacts remain possible.
- R114 restores the pre-R105/R90 baseline GPU behaviour. R111/R112 experimental GPU
  patches are **not** part of this baseline and are not merged here.
- Boot time on the verified device is still long; first boot and clean-start timings are
  not claimed and should not be generalized.
- Some apps or system surfaces may show black frames, missing content, incorrect colours
  or instability; the verified Home Screen / Settings / Safari start page result does not
  imply general app compatibility.
- Existing device data must not be assumed portable between signing identities, package
  names or baselines. Closed-alpha device testing must not wipe existing Guest data
  without explicit owner authorization.

## Source / packaging notes

- The repository contains **no APK**, no firmware and no Apple system image. No public
  APK download or GitHub Release is provided.
- `third_party/reims-vgpu/` is the exact R114 working snapshot. Its exact composition
  is upstream `abc5591f` + prepare + patches `0001`–`0023` + `0028` + the five-file
  diagnostic delta in `gpu/patches/reims-vgpu-r114-diag.diff`; patches `0024`–`0027`
  are preserved in the main patch directory as historical experiments but are not applied
  in the snapshot. `gpu/r114-series.conf` and `scripts/gpu-sources.sh reims-vgpu` select
  this exact R114 recipe, including the diagnostic delta; `scripts/gpu-sources.sh
  metal2vulkan` applies all 48 patches and copies the pinned `Cargo.lock`.
- Re-applying patches to a newer upstream commit is not guaranteed to apply cleanly
  without review.
- `third_party/metal2vulkan/Cargo.lock` is included even though upstream ignores
  `Cargo.lock`; it records the R114 dependency resolution and is not a claim that future
  `cargo update` runs are forbidden.
- The public-source check for this repository is a static completeness check, not a full
  reproducible-build certification. R115.1 verified GPU source-preparation consistency
  from a fresh clone against the R114 snapshots, but no full clean-host APK build or
  bit-for-bit reproducible build was performed in this round.

## Legal / rights notes

See `docs/THIRD-PARTY-RIGHTS.md` and `THIRD-PARTY-NOTICES.md`. In particular:

- The app icon and boot artwork (6 PNG files) are stated by the owner to be AI-generated;
  exact generation tool/terms and whether any third-party input was used are not recorded
  in this repository and should be documented by the owner if needed.
- Upstream iDroid names/pictures are reserved by upstream `TRADEMARKS.md`. The guest
  installer build path now uses `assets/f18droid-installer-logo.svg`; the upstream
  website source under `site/` and the generated upstream web SVGs under `assets/` are
  retained for attribution/reference and are not deployed or used as F18droid branding.
- Historical activation/compatibility code inherited from upstream is retained as part of
  the R114 baseline and is not modified by this source release. GPL does not resolve
  separate third-party/Apple terms or legal restrictions; see
  `docs/THIRD-PARTY-RIGHTS.md` for the file-level inventory and the need for owner/legal
  review before distributing binaries.
- AI-generated or upstream materials do not imply any endorsement by Apple, Google or the
  upstream iDroid project.