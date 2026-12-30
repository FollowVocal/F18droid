# Architecture

F18droid builds on the upstream [`tiann/iDroid`](https://github.com/tiann/iDroid) architecture: an Android application runs an iOS-compatible user-space environment by providing a Darwin/Mach/BSD/IOKit compatibility kernel (`ikernel`), Guest services, and an optional paravirtual GPU path. F18droid keeps that architecture and maintains its own app identity, display/camera integration, GPU source pins, and public packaging.

The frozen 0.4.0 baseline is the R118.6 display-system source on top of earlier R116–R118 work. The upstream detailed architecture snapshot is retained at [upstream/architecture-iDroid.md](upstream/architecture-iDroid.md) and the earlier F18droid overview at [F18DROID-ARCHITECTURE.md](F18DROID-ARCHITECTURE.md); this page is the current entry point.

## High-level components

```
Android app (app/)
  ├─ UI, first-run setup, settings, IPA install, display modes
  ├─ libikernel.so (kernel/) — user-space Darwin compatibility kernel
  │    ├─ Mach / BSD / IOKit compatibility
  │    ├─ Guest services and IPC
  │    └─ GPU bridge and display/framebuffer links
  ├─ libfwprep.so (tools/fwprep/) — firmware preparation and panel logic
  ├─ display relay / display links (tools/display-relay.c, kernel/display_link.h)
  └─ gpu-host (gpu/host/) — Android process hosting the paravirtual GPU
       ├─ reims-vgpu (guest Metal driver + host runtime)
       ├─ metal2vulkan (Metal → Vulkan translation)
       ├─ system Vulkan driver or optional Turnip via libadrenotools
       └─ AHardwareBuffer display output

Guest components (guest/)
  ├─ installer (Install.app / idroid-installd)
  ├─ audio driver (iDroidAudio.driver)
  ├─ camera provider (ISP.mediacapture)
  ├─ DNS helper (idroid-dns)
  └─ clipboard / share extension
```

## Display and cutout path

- `PhoneDisplay` and `Device` select the Guest display profile: D27 (iPhone 14, default) or D93 (iPhone 17,1 / iPhone 16 Pro).
- The app reads the Android `DisplayCutout` Region and classifies camera windows. Invalid geometry falls back to stock layout.
- Accepted cutout geometry is passed to the kernel and Guest as the camera-hole specification; D93 SpringBoard uses it to place the Dynamic Island relative to the physical aperture. D27 keeps its stock notch layout.
- Display modes (`auto`, `fit`, `fill`, `native`, `pixel-perfect`) recalculate panel geometry and refresh cutout state at runtime. Non-fullscreen modes do not pursue physical cutout alignment.

## Camera path

- `CameraLink` / `CameraEncoder` connect the Android Camera2 pipeline and the Guest camera provider (`guest/camera/`).
- `VirtualCameraMetadata` and `CameraZoomBar` expose D27/D93 camera capabilities; D93 includes 0.5× ultra-wide, 1×/2×, and a 5× telephoto compatibility control.
- `HeifExifInjector` and media-store synchronization handle HEIF/HEIC export and photo metadata; Live Photo paths connect capture and media import.
- See [CAMERA.md](CAMERA.md) for the verified scope; camera smoke coverage in 0.4.0 is limited.

## GPU path

1. **Guest Metal driver** (`reims-vgpu` guest bundle under `assets/gpu/`).
2. **Kernel GPU bridge** (`kernel/gpu.cpp`, `gpu_link.h`) forwards Guest GPU work to `gpu-host` and maps shared memory.
3. **GPU host and runtime** (`gpu/host/`) runs `reims-vgpu` with `metal2vulkan`, translating Metal commands and shaders to Vulkan on the Android device.

F18droid's modifications are preserved as patch series under `gpu/patches/`:

- `gpu/patches/metal2vulkan/` — pinned upstream plus the recorded patch series.
- `gpu/patches/reims-vgpu/` — preparation script plus numbered patches.
- `gpu/patches/mesa/` — optional Mesa/Turnip recipe notes.
- `gpu/host/` — GPU initialization policy, failure fallback, Vulkan Adapter, and PeerWatcher cleanup.
- `third_party/` — corresponding-source snapshots for `metal2vulkan`, `reims-vgpu`, and `libadrenotools`.

The default GPU build includes the Turnip driver alongside the system Vulkan driver option. Turnip being packaged is not a validation result for any specific Adreno GPU. See [GPU.md](GPU.md) and [gpu/README.md](../gpu/README.md).

## Firmware and initialization boundary

- F18droid does not include Apple firmware, IPSW files, system images, or Apple binaries.
- `tools/fwprep/` prepares user-supplied Apple firmware and metadata on the Android side.
- `kernel/` and `guest/` provide the runtime compatibility layer.
- Initialization, network policy, kernel, and authentication/security boundaries are inherited from upstream with documented modifications; see [MODIFICATIONS.md](../MODIFICATIONS.md) and [SOURCE-MAPPING.md](../SOURCE-MAPPING.md).

## Source layout and build flow

- `scripts/build.sh` builds and verifies `ikernel`, installing the binary under `build/android/ikernel`.
- `scripts/build-gpu.sh` builds the GPU host library, compile helper, and Metal bundle from the pinned GPU snapshots.
- `scripts/build-camera.sh`, `build-audio.sh`, `build-dns.sh`, and `build-installer.sh` build Guest components (macOS/Xcode needed for iOS targets).
- `scripts/build-fwprep.sh android` builds the Go firmware-preparation library.
- `scripts/build-apk.sh` packages the app, native libraries, GPU assets, and Guest components.

See [BUILD.md](BUILD.md) for the current build entry point and [BUILDING.md](../BUILDING.md) for detailed pinned-source instructions.

## Public identity

- App name: **F18droid**.
- Package ID: `org.f18droid.panel.preview` for Preview releases; stable package template is `org.f18droid.panel`.
- Internal Java/JNI namespace remains `dev.idroid.panel` for compatibility with native libraries and Guest daemon names; the Android `applicationId` is substituted at build time.
- Preview signing uses the existing internal Preview test certificate; it is not a Google Play production identity.
