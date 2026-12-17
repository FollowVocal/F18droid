# F18droid Architecture Overview

F18droid builds on the upstream `tiann/iDroid` architecture: an Android application runs
an iOS-compatible user-space system by providing a Darwin/Mach/BSD/IOKit compatibility
kernel (`ikernel`), guest-side services and an optional GPU acceleration path. F18droid
keeps the existing architecture and R114/378 baseline while adding an independent app
identity, GPU source/patch pinning and public source packaging. The upstream detailed
architecture document is retained at [`docs/architecture.md`](architecture.md).

## High-level components

```
 Android app (app/)
   ├─ UI / first-run / settings / IPA install (Java + JNI: app/jni/display.c)
   ├─ libikernel.so (kernel/) — user-space Darwin compatibility kernel
   │    ├─ Mach / BSD / IOKit compatibility
   │    ├─ guest services & IPC
   │    └─ GPU bridge (kernel/gpu.cpp, gpu_link.h)
   ├─ libfwprep.so (tools/fwprep/) — Go firmware preparation/panel logic
   ├─ graphics relay / display (tools/display-relay.c, kernel/display_link.h)
   └─ gpu-host (gpu/host/) — Android process hosting the paravirtual GPU
        ├─ libreims_vgpu.so + libreims_vgpu_compile.so (reims-vgpu)
        │    └─ metal2vulkan runtime (third_party/metal2vulkan)
        ├─ device Vulkan driver (or optional Turnip via libadrenotools)
        └─ AHardwareBuffer display output

 Guest components (guest/)
   ├─ installer (Install.app / idroid-installd)
   ├─ audio driver (iDroidAudio.driver)
   ├─ camera provider (ISP.mediacapture)
   ├─ DNS helper (idroid-dns)
   └─ clipboard / share extension
```

## GPU path

The GPU path has three layers:

1. **Guest Metal driver** (`reims-vgpu` guest bundle, built for iOS and stored under
   `assets/gpu/reims-graphics.bundle`).
2. **ikernel GPU bridge**: forwards guest GPU calls over a socket to `gpu-host` and maps
   shared memory.
3. **GPU host + runtime**: `gpu-host` implements the device side using `reims-vgpu` and
   `metal2vulkan`, which translates Metal commands/shaders to Vulkan on the Android
   device's GPU.

F18droid's changes are maintained as patch series under `gpu/patches/`:

- `gpu/patches/metal2vulkan/`: 48 patches on upstream `ea3ae5c`, producing R114
  `9eefd45`.
- `gpu/patches/reims-vgpu/`: `prepare.sh` + `android-as-linux.py` + 28 numbered patches
  maintained against upstream `abc5591f`. The exact R114 snapshot applies patches
  `0001`–`0023` and `0028` plus the five-file diagnostic delta in
  `gpu/patches/reims-vgpu-r114-diag.diff`; patches `0024`–`0027` are retained in the
  series but not applied in the R114 snapshot (see `SOURCE-MAPPING.md`).
  `gpu/r114-series.conf` encodes this default R114 recipe for `scripts/gpu-sources.sh`
  (including the metal2vulkan pinned `Cargo.lock`; unselected patches remain on disk).
- `gpu/patches/mesa/`: optional Mesa Turnip patches for the alternate driver target
  (not used by the R114 APK).

The full source snapshots are vendored under `third_party/` for corresponding-source
completeness. See `gpu/README.md` and `docs/gpu/` for deeper upstream engineering notes.

## Firmware and initialization boundary

- F18droid does not include Apple firmware, IPSW, system images or Apple binaries.
- `tools/fwprep/` prepares user-supplied Apple firmware and metadata on the Android side;
  `kernel/` and `guest/` provide the runtime compatibility layer.
- The R114 baseline retains upstream initialization, network policy, kernel, swap
  synchronization and authentication/security code unchanged. Public source changes are
  limited to documentation, sanitization, repository hygiene and the installer icon
  vector path (see `MODIFICATIONS.md`).

## Source layout and build flow

- `scripts/build.sh` builds `ikernel`.
- `scripts/build-gpu.sh` builds the GPU host library, compile helper and Metal bundle
  from `work/src/{reims-vgpu,metal2vulkan}` (or copied `third_party/` snapshots).
- `scripts/build-camera.sh`, `build-audio.sh`, `build-dns.sh`, `build-installer.sh`
  build the guest components (macOS/Xcode for iOS targets).
- `scripts/build-fwprep.sh android` builds the Go firmware-preparation library.
- `scripts/build-apk.sh` packs the app, native libraries, GPU assets and guest components.

See `BUILDING.md` for commands, toolchains and the component-to-source map.

## F18droid public identity

- App name: **F18droid**.
- Stable package ID template: `org.f18droid.panel`; R114 internal preview identity:
  `org.f18droid.panel.preview` (retained in `app/preview.properties` for correspondence).
- Internal Java/JNI namespace remains `dev.idroid.panel` for compatibility with native
  libraries and guest daemon names; the Android `applicationId` is substituted at build
  time by `scripts/build-apk.sh`.
- Icon: AI anime-style launcher icon (`ic_launcher_anime`); boot artwork:
  `boot_anime.png`. The guest installer uses the F18droid vector
  `assets/f18droid-installer-logo.svg`.