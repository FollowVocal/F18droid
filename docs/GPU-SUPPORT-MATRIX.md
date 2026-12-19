# GPU Support Matrix — R116.5 / build 1171

This document states what is **actually verified** for the public R116.5 source baseline and
what is only upstream evidence, optional future work, or unverified. It is not a
compatibility guarantee.

Status labels used below:

- **F18droid verified:** real-device evidence exists for an F18droid build.
- **Upstream tested / documented:** evidence exists in upstream iDroid/metal2vulkan/Mesa
  documentation, but it has **not** been validated for F18droid R116.5.
- **Unverified:** no real-device validation; do not claim support.
- **Optional / not bundled:** source pins exist, but the component is not in the R116.5
  APK.

## Summary

| GPU family | Upstream evidence | F18droid R116.5 status | Notes / remaining limits |
| --- | --- | --- | --- |
| **ARM Mali-G2 Ultra NX MC12** (MediaTek MT6995 / Dimensity 9600 Pro) | Upstream positions standard feature floor for this class | **F18droid verified** (one device family: OPPO PMX110, Android 17, system Vulkan driver, standard floor) | R114 / 378 baseline accepted; R116.2-B / 386 → R116.5 / 1171 in-place upgrade verified with Guest data retained, updated bundle loaded, shader cache 2470 written, Home Screen reached; owner confirmed Home Screen, FPS overlay, settings entry and basic interaction. Dedicated paths for #1989/#2413/#2495/#2768/#2840 remain partially verified/not triggered; no broad app compatibility claim. |
| **Qualcomm Adreno 6xx** | Upstream Turnip path is aimed at Adreno 6xx/7xx; per-SKU results are not listed | **Unverified** | Typical vendor drivers may be below metal2vulkan's feature floor; Turnip + libadrenotools is not bundled in the R116.5 APK. Needs a real device. |
| **Qualcomm Adreno 7xx** (e.g. 740) | Upstream reports Turnip work on Adreno 740 when the vendor driver is below the floor | **Unverified** | System driver is the only default path here; Turnip is an optional, non-vendored target. Do not infer support from upstream results. |
| **Qualcomm Adreno 8xx** (e.g. 840) | Upstream reports a standard-floor platform on Adreno 840 | **Unverified** | No F18droid device validation for R116.5; no bundled Turnip. |
| **ARM Mali-G57 MC2** (e.g. Helio G99/G100) | Upstream reports PanVK/Small Floor experiments on a specific device | **Unverified** | PanVK is optional research only, not bundled or validated by F18droid. |
| **ARM Mali-G76 / G77 / G78 / G710 / G715** | Some models have upstream test/documentation evidence (for example G715/G78 in upstream notes); others do not | **Unverified** | Do not generalise one Mali generation's result to another. No F18droid R116.5 device acceptance. |
| **ARM Mali-G720 / G725 / G925** | Upstream documents specific `logicOp` / `dualSrcBlend` constraints for some models | **Unverified** | Feature-gap fallbacks are not a claim of working rendering; no F18droid R116.5 validation. |
| **Samsung Xclipse** | No upstream F18droid validation available | **Unverified** | No formal support claim. |
| **PowerVR** (C-Series / D-Series) | Upstream documents specific viewport/tile-image requirements | **Unverified** | Needs real-device capability capture and validation; no F18droid R116.5 acceptance. |

## Hardware and runtime boundaries

- The runtime checks real Vulkan capabilities; it must not report unavailable features
  as present just to start. Devices lacking hard requirements cannot be supported by
  merely editing a model name or enabling a flag.
- `shaderInt64`, `shaderOutputLayer` and similar optional features are handled through
  the existing floor/compatibility logic; low-floor devices still need real device
  testing. Where a capability is genuinely absent, only a validated fallback (for
  example a separately built alternate driver) is meaningful.
- `libadrenotools`, Mesa Turnip and PanVK are listed as optional pins in
  `gpu/sources.lock`; they are **not** included in the R116.5 APK. Any future driver
  bundle must add the corresponding license notices and pass device validation.
- The R116.5 update includes targeted upstream GPU fixes (#1989, #2413, #2495, #2768,
  #2840) and shader cache semantics version 2470. These fixes do not expand the list of
  officially verified devices or guarantee broad game/app compatibility.
- No game performance, frame-rate or broad compatibility claims are made. See
  `KNOWN-ISSUES.md` for the current evidence limits and known baseline failures.

## How to report a new GPU result

Use the bug report template and include the exact device model, SoC/GPU, Android version,
Vulkan driver version, install/upgrade path, exact build/tag, and whether the result was
observed on a real device or only in static/offline tests. Remove serial numbers, personal
paths, private logs and credentials before posting.