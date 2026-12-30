# GPU Support Matrix — R116.8 / build 1196 (Historical Snapshot)

> This matrix records the earlier R116.8 evidence scope. For the 0.4.0 entry point and
> current Turnip packaging boundary, see [GPU.md](GPU.md).

This document states what is **actually verified** for the public R116.8 source baseline
and what is only upstream evidence, optional future work, or unverified. It is not a
compatibility guarantee, and it does **not** claim universal GPU compatibility.

Status labels used below:

- **F18droid verified (partial):** real-device evidence exists for an F18droid build of
  this candidate series; scope is limited to what is stated.
- **Upstream tested / documented:** evidence exists in upstream iDroid/metal2vulkan/Mesa
  documentation, but it has **not** been validated for F18droid R116.8.
- **Unverified:** no real-device validation; do not claim support.
- **Optional / not bundled:** source pins exist, but the component is not in the R116.8
  APK.

## Summary

| GPU family | Upstream evidence | F18droid R116.8 status | Notes / remaining limits |
| --- | --- | --- | --- |
| **ARM Mali-G2 Ultra NX MC12** (MediaTek MT6995 / Dimensity 9600 Pro) | Upstream positions standard feature floor for this class | **F18droid verified (partial)** — one owner-operated device family: OPPO PMX110, Android 17, system Vulkan driver 1.4.349 | R116.8 candidates 1193, 1194 and 1195 were reported normal by the owner. Candidate 1196 had a data-preserving 1195 → 1196 in-place install and normal GPU Host/Guest startup, Adapter actual load, fallback, PeerWatcher concurrency/disconnect/reconnect and fixed Swap build checks. Earlier 1196 testing had an intermittent flicker report; after an ordinary exit/restart the owner reported no obvious flicker, and E-II found no stale Host/Adapter state. **Flicker root cause is not confirmed** and there is **no direct 1171 → 1196 real-device upgrade record**. Dedicated paths for individual fixes remain partially verified/not triggered; no broad app compatibility claim. |
| **Qualcomm Adreno 6xx** | Upstream Turnip path is aimed at Adreno 6xx/7xx; per-SKU results are not listed | **Unverified** | R116.8 #3061 makes `storageBuffer16BitAccess` optional for Adreno 6xx instead of a hard requirement, but this is not device validation. libadrenotools/linkernsbypass source is bundled; Turnip/PanVK is not bundled and the system driver remains the default. Needs a real device. |
| **Qualcomm Adreno 7xx** (e.g. 740) | Upstream reports Turnip work on Adreno 740 when the vendor driver is below the floor | **Unverified** | System driver is the only default path; Vulkan Adapter (`--adapt` / auto fallback path) exists for low-version drivers, but low-version Vulkan conversion is not fully validated on real hardware. Turnip is not bundled. Do not infer support from upstream results. |
| **Qualcomm Adreno 8xx** (e.g. 840) | Upstream reports a standard-floor platform on Adreno 840 | **Unverified** | No F18droid device validation for R116.8; no bundled Turnip/PanVK. Do not misidentify the Mali-G2-Ultra test device as Adreno 840. |
| **ARM Mali-G57 MC2** (e.g. Helio G99/G100) | Upstream reports PanVK/Small Floor experiments on a specific device | **Unverified** | PanVK is not officially integrated; not bundled or validated by F18droid. |
| **ARM Mali-G76 / G77 / G78 / G710 / G715** | Some models have upstream test/documentation evidence; others do not | **Unverified** | Do not generalise one Mali generation's result to another. R116.8 #2772 A+B sampler/vertex-stride and related translator fixes are present but remain unverified on these devices. No F18droid R116.8 device acceptance. |
| **ARM Mali-G720 / G725 / G925** | Upstream documents specific `logicOp` / `dualSrcBlend` constraints for some models | **Unverified** | Feature-gap fallbacks are not a claim of working rendering; no F18droid R116.8 validation. |
| **Samsung Xclipse** | No upstream F18droid validation available | **Unverified** | No formal support claim. |
| **PowerVR** (C-Series / D-Series) | Upstream documents specific viewport/tile-image requirements | **Unverified** | Needs real-device capability capture and validation; no F18droid R116.8 acceptance. |

## Hardware and runtime boundaries

- The runtime checks real Vulkan capabilities; it must not report unavailable features
  as present just to start. Devices lacking hard requirements cannot be supported by
  merely editing a model name or enabling a flag.
- `shaderInt64`, `shaderOutputLayer` and similar optional features are handled through
  the existing floor/compatibility logic; low-floor devices still need real-device
  testing. Where a capability is genuinely absent, only a validated fallback (for
  example a separately built alternate driver) is meaningful.
- **Vulkan Adapter:** `libidroid_vulkan.so` (`vulkan_shim.c` + `vulkan_adapt.c`) can be
  selected explicitly with `--adapt` / `app/gpu-adapt`, and is also attempted in the
  ordinary GPU initialization failure fallback path. It is not a guarantee that every
  Vulkan 1.1/1.2 driver works; the converted path lacks complete target-hardware
  validation.
- **GPU initialization state machine / fallback:** failed attempts are isolated and
  closed before the next attempt, reducing stale GPU Host/socket state. The audit after
  an ordinary restart found no stale Host process, `gpu-host.args` or `gpu-adapt` marker
  in the default `gpu-driver=system` path.
- **PeerWatcher:** `peer-watch` detects Guest disconnect/hang-up and wakes blocked waits
  for cleanup; polling fallback exists. Host-side concurrency/disconnect/reconnect
  checks are present; some real-device Android scenarios remain unverified.
- **libadrenotools / Mesa Turnip / PanVK:** libadrenotools and its linkernsbypass
  submodule are vendored in `third_party/libadrenotools/` under BSD-2-Clause and are used
  by the Adapter shim/hooks. Mesa Turnip and PanVK are listed only as optional pins in
  `gpu/sources.lock`; they are **not** integrated or bundled in the R116.8 candidate.
  PanVK is not officially integrated.
- The R116.8 baseline includes retained R116.5 GPU fixes (#1989, #2413, #2495, #2768,
  #2840), plus #3061, #3445, #3658, #3663, #2772 A+B, Shader Translator 2473, GPU
  initialization/fallback, Vulkan Adapter, PeerWatcher, and kernel build configuration
  verification. These fixes do not expand the list of officially verified devices or
  guarantee broad game/app compatibility.
- The R116.8 candidate had an intermittent flicker report during testing; the root
  cause is **not** confirmed and the issue is **not** claimed resolved. Wallpaper and
  Extended Range work remain deferred.
- No game performance, frame-rate or broad compatibility claims are made. See
  `KNOWN-ISSUES.md` for the current evidence limits and known baseline failures.

## How to report a new GPU result

Use the bug report template and include the exact device model, SoC/GPU, Android version,
Vulkan driver version, install/upgrade path, exact build/tag, and whether the result was
observed on a real device or only in static/offline tests. Remove serial numbers, personal
paths, private logs and credentials before posting.
