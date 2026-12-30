# Building F18droid from Source (R116.8 / build 1196 Detailed Reference)

> Current build entry point: [docs/BUILD.md](docs/BUILD.md). This file remains the detailed
> reference for pinned GPU sources, patch series, and the R116.8 build configuration.

This document describes the public source layout for the frozen **R116.8 / build 1196**
baseline (public source tag `v0.1.0-alpha.1-r116.8`). It is a source-build guide only;
no public APK is released here.

Builds are intended to run on a Unix-like development system with documented tools
(Android SDK/NDK, JDK 17, Go, CMake/Ninja, Rust toolchain, Clang/LLVM). The exact older
F18droid build host used for historical candidates was macOS; Linux hosts may work with
appropriate Android NDK/toolchain packages. No build environment is guaranteed to be
reproducible bit-for-bit across toolchains.

## 1. Prerequisites

- Android SDK with platform/build-tools and a compatible **Android NDK** (set
  `ANDROID_HOME` / `ANDROID_NDK_HOME`; see `gpu/env.sh` and `scripts/build.sh`).
- JDK 17 (`javac`, `java`, `apksigner`, `zipalign`).
- Go (for `tools/fwprep` and guest components).
- CMake 3.22+, Ninja, Python 3, `llvm-nm` and standard Unix build tools.
- Rust/Cargo for `metal2vulkan` / `reims-vgpu` GPU host builds.
- A local Android test device for runtime installation (not required for source-only
  packaging instructions).
- A local test keystore of your own choosing for local APKs. **Never commit it.**

## 2. GPU sources (exact R116.8 pins)

The exact frozen source is vendored under `third_party/`:

| Component | Snapshot / origin | Public source form |
| --- | --- | --- |
| metal2vulkan | `853d7dab1b78...` = upstream `ea3ae5c09571...` + patches `0001`–`0058` | `third_party/metal2vulkan/` (with pinned `Cargo.lock` SHA-256 `fe49a80c...d501fa`) |
| reims-vgpu | `06040cfa599a...` = upstream `abc5591f0530...` + `prepare.sh` + patches `0001`–`0042` | `third_party/reims-vgpu/` (with pinned `Cargo.lock` SHA-256 `e7894f16...46fdbd`; `vendor/qemu` at `cb715e98`) |
| libadrenotools | `8fae8ce254df...` | `third_party/libadrenotools/` (BSD-2-Clause) |
| linkernsbypass | `aa3975893d83...` (submodule) | `third_party/libadrenotools/lib/linkernsbypass/` (BSD-2-Clause) |

To build, place the snapshots at the paths expected by `gpu/env.sh` and `scripts/build-gpu.sh`
(default `work/src/<component>`):

```sh
mkdir -p work/src
cp -a third_party/metal2vulkan work/src/metal2vulkan
cp -a third_party/reims-vgpu work/src/reims-vgpu
cp -a third_party/libadrenotools work/src/libadrenotools
```

Alternatively, prepare the two patched components from their pinned upstream commits:

```sh
scripts/gpu-sources.sh reims-vgpu metal2vulkan
```

That clones the upstream pins, runs `reims-vgpu/prepare.sh` where applicable, applies
all patches selected by `gpu/r116.8-series.conf` (reims-vgpu `0001`–`0042`,
metal2vulkan `0001`–`0058`) and copies the pinned `Cargo.lock` files. For `libadrenotools`
and `linkernsbypass`, copy the vendored `third_party/libadrenotools` snapshot or fetch
the pinned upstream sources; both must be present under `work/src/libadrenotools`
(submodule `lib/linkernsbypass` materialized; no empty submodule).

To check that the public series reproduces the snapshots without replacing the working
copy:

```sh
scripts/test-gpu-patches.sh series
```

This runs in `build/gpu-patches` by default and is a source/patch-consistency check; it
does not build or validate an APK on a device. It may take some minutes and network
access is needed for the pinned upstream repositories.

## 3. Kernel (`ikernel`)

The R116.8 kernel build uses a dedicated build directory and a fixed Swap configuration:

- `kernel/swap-build-config.cmake` defines `SWAP_PACE_EXPERIMENT=1` and
  `SWAP_DIAG_DETAIL=0` as compile definitions on the kernel target. Do not override
  these macros in shell environment for a release candidate.
- `scripts/build.sh` configures/builds in `build/kernel-android`, runs
  `scripts/verify-kernel-build.py` to check the actual compile flags, source/component
  provenance and binary manifest, and installs `build/android/ikernel`.

Typical invocation:

```sh
scripts/build.sh
```

The resulting `build/android/ikernel` and build manifest are required inputs to the APK
packaging step. `scripts/build-apk.sh` refuses to package if the kernel build manifest
is missing or does not match the fixed configuration.

## 4. GPU host, Adapter shim and hooks

`scripts/build-gpu.sh` builds the GPU components using sources under
`work/src/<component>` (or `IDROID_GPU_SRC` override). Relevant parts:

```sh
scripts/build-gpu.sh host    # builds the native GPU host using reims-vgpu + metal2vulkan
scripts/build-gpu.sh shim    # builds libidroid_vulkan.so (Vulkan Adapter) and hooks
scripts/build-gpu.sh bundle  # builds the iOS GPU bundle (requires macOS/Xcode/iOS SDK)
```

`host` and `shim` are needed for the Adapter / hook libraries (`libidroid_vulkan.so`,
`libhook_impl.so`, `libmain_hook.so`, `libfile_redirect_hook.so`,
`libgsl_alloc_hook.so`). `bundle` is for the guest-side `reims-graphics` bundle and
is typically built on macOS with Xcode. `gpu/env.sh` exports NDK compiler/toolchain
paths; do not hard-code local paths into tracked files.

`shim` uses `work/src/libadrenotools` (including its materialized
`lib/linkernsbypass`). If that directory is missing, copy
`third_party/libadrenotools` into `work/src/libadrenotools` first.

Shader cache semantics version is defined by metal2vulkan source
(`SEMANTICS_VERSION = 2473`); do not manually edit generated cache files or clear
application/Guest caches during build or testing.

## 5. Guest components and firmware preparation

- `scripts/build-camera.sh`, `scripts/build-audio.sh`, `scripts/build-dns.sh` and
  `scripts/build-installer.sh` build separate guest components (macOS/Xcode for iOS
  targets).
- `scripts/build-fwprep.sh android` builds the Go firmware-preparation library.
- `tools/fwprep` prepares user-supplied Apple firmware metadata. No Apple firmware,
  IPSW or system image is included in this repository; do not commit one.

## 6. Android app packaging (local build only)

App identity templates:

- `app/standalone.properties` — standalone identity template (`org.f18droid.panel`,
  versionCode 1196, versionName `0.1.0-alpha.1`, `CHANGE_ME` signing placeholders).
- `app/preview.properties` — R116.8-E internal preview identity
  (`org.f18droid.panel.preview`, versionCode 1196, versionName
  `0.1.0-alpha.1-preview-r116.8e`). Internal Java/JNI namespace stays `dev.idroid.panel`;
  `scripts/build-apk.sh` substitutes the Android `applicationId` at build time.

Create a local properties copy with your own test keystore and build:

```sh
cp app/standalone.properties app/local.properties
# edit app/local.properties: set your own SIGNING_STORE/ALIAS/PASS values
# (never commit app/local.properties or your keystore)

scripts/build-apk.sh app/local.properties
```

Useful packaging inputs produced by earlier steps:

- `build/android/ikernel` plus verified kernel build manifest;
- `build/gpu/` host artifacts, Adapter shim and hook libraries;
- `build/gpu/bundle/...` (or staged `assets/gpu/...`) guest GPU bundle;
- guest components and `build/fwprep/libfwprep.so`;
- `assets/NOTICES.txt` / license notice updates generated by the build scripts.

Do not upload locally built APKs to GitHub Releases or public channels. Local builds are
for testing only and remain subject to GPL/LGPL/BSD corresponding-source and notice
obligations if distributed.

## 7. Tests and source checks

- Host tests: `scripts/test-host.sh` (Linux/macOS host-side tests; macOS host tests may
  cover different subsystems). Reports must state what actually ran and what failed or
  was not executed.
- GPU patch consistency: `scripts/test-gpu-patches.sh series` (apply/save equivalence).
  `commits` also runs per-commit `cargo check` on a Linux/Host Rust toolchain and can be
  sensitive to toolchain versions; do not equate toolchain differences with proof that
  the product has no defects or with a pass of device tests.
- Guest/device tests are separate and require a test device. No public APK is shipped
  by this repository.

## 8. Public snapshot notes

- Exact source mapping: `SOURCE-MAPPING.md`; public modifications vs baseline:
  `MODIFICATIONS.md`; known limits: `KNOWN-ISSUES.md` and
  `docs/GPU-SUPPORT-MATRIX.md`.
- `licenses/` contains GPL/LGPL/BSD texts, Go/Rust inventory and third-party notices.
  Preserve upstream `LICENSE`/NOTICE files under `third_party/`.
- Public source tag: `v0.1.0-alpha.1-r116.8`. Old tags `r116.5` and
  `v0.1.0-alpha.1` remain for traceability.
