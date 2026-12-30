# GPU and Graphics Support

F18droid renders the iOS Guest through a paravirtual GPU host and a Metal-to-Vulkan translation path. Support depends on the Android device, SoC, Vulkan driver, and the Guest workload. This page states the 0.4.0 scope and evidence limits; the historical R116.8 device matrix is retained at [GPU-SUPPORT-MATRIX.md](GPU-SUPPORT-MATRIX.md).

## Graphics stack

| Layer | Component | Role |
| --- | --- | --- |
| Guest | `reims-vgpu` guest Metal driver | Implements the Guest-facing Metal device and resources |
| Kernel bridge | `kernel/gpu.cpp`, `gpu_link.h` | Forwards GPU calls over a socket and maps shared memory |
| Host runtime | `gpu/host/`, `reims-vgpu`, `metal2vulkan` | Translates Metal commands and shaders to Vulkan |
| Driver | Android system Vulkan driver or packaged Mesa Turnip/Freedreno | Executes Vulkan on the Android GPU |
| Presentation | `AHardwareBuffer` / display links | Delivers rendered frames to the Android panel |

F18droid maintains its GPU changes as patches and pinned source snapshots:

- `gpu/patches/metal2vulkan/` and `gpu/patches/reims-vgpu/`
- `gpu/patches/mesa/` for optional Mesa/Turnip work
- `third_party/metal2vulkan/`, `third_party/reims-vgpu/`, `third_party/libadrenotools/`
- `gpu/host/` for initialization policy, failure fallback, Vulkan Adapter, and PeerWatcher cleanup

## Implemented in 0.4.0

- **Reims VGPU:** Guest Metal driver and host runtime integration.
- **Metal2Vulkan:** Metal command and shader translation in the GPU host path.
- **GLES2/GLES3 compatibility:** Host-path compatibility work for GLES2/GLES3 workloads.
- **Mesa Turnip/Freedreno integration:** Turnip driver artifacts are included in the default 0.4.0 GPU build alongside the system Vulkan driver path, with `libadrenotools` / `linkernsbypass` support code.
- **Fallback and lifecycle:** GPU initialization policy, Vulkan Adapter fallback, and Guest disconnect/cleanup handling.

## Verification boundaries

- **Adreno 840:** Turnip is packaged, but **full hardware compatibility on Adreno 840 is NOT VERIFIED**.
- **Adreno 6xx / 7xx / 8xx generally:** not verified by F18droid. Do not infer support from upstream reports or from packaging.
- **ARM Mali families:** one owner-operated Mali-G2 Ultra NX MC12 / OPPO PMX110 environment produced partial R116.8 evidence (see the historical matrix). Other Mali models are unverified.
- **Vulkan Adapter:** can be selected explicitly or attempted as a failure fallback; the converted low-version driver path is not broadly validated.
- **PanVK:** not officially integrated.
- **Performance:** no broad frame-rate, game-compatibility, or performance claims are made.

## Evidence labels

Use the repository status vocabulary when reporting a GPU result: **Verified**, **Partially verified**, **Experimental**, **Not verified**, **PASS / PARTIAL / FAIL**. Packaging a driver is not a PASS result, and static or host tests are not device validation.

When reporting a result, include the device model, SoC/GPU, Android version, Vulkan driver version, exact F18droid version/tag, install path, and whether it was observed on a real device. Remove serial numbers, private paths, logs, and credentials first.

## Reporting

Use the Bug Report issue template and attach only redacted evidence. Do not upload APKs, firmware, signing keys, or unredacted logs. Historical GPU engineering notes live under [gpu/](../gpu/README.md) and [docs/gpu/](gpu/README.md).
