# Building F18droid

This document describes how the R114 / 378 source tree is organised and how to build it
locally with your own signing key. It is a build guide, not a claim that every build is
bit-for-bit reproducible across toolchains.

**Never commit a keystore, password, token, local path, device serial, or personal log.**
Use your own test key for local builds. The R114 preview signing key is **not** included.

## Toolchains used for the R114 build

The R114 baseline was built with the following toolchain family (recorded in the private
R114 manifests):

- Android NDK `29.0.14206865`, Android SDK platform / build-tools around API 36–37,
  OpenJDK 21
- CMake, Ninja, Python 3, `patch`
- Go 1.27.x (`tools/fwprep/go.mod` / `go.sum` pin modules)
- Rust via `rustup`, nightly toolchain pinned in each component's `rust-toolchain.toml`
  (`third_party/metal2vulkan/rust-toolchain.toml` and
  `third_party/reims-vgpu/rust-toolchain.toml`), with target `aarch64-linux-android`
- macOS + Xcode (iPhoneOS SDK) for guest components and the iOS Metal bundle
- Linux hosts can build the Android kernel, host library and `fwprep` with the NDK/Go/Rust
  toolchains; `RVG_COMMITTED_METALLIBS=1` uses the committed metallibs where a Mac Metal
  compiler is unavailable (see `gpu/README.md`).

## Environment template

Copy `.env.example` to a local file (for example `.env.local`) and adjust it to your
machine. `.env.local` is ignored by Git.

```sh
cp .env.example .env.local
# edit .env.local with your local SDK/NDK paths and a local test keystore
set -a; . ./.env.local; set +a
```

## Getting the source

This repository is an official GitHub fork of `tiann/iDroid`; `origin` is the F18droid
repository and `upstream` is `tiann/iDroid`.

```sh
git clone https://github.com/FollowVocal/F18droid.git
cd F18droid
git remote add upstream https://github.com/tiann/iDroid.git
# Do not pull/merge upstream automatically: it would overwrite F18droid changes.
```

`main` contains the sanitized R114 stable source tree. `third_party/metal2vulkan/` and
`third_party/reims-vgpu/` contain the exact GPU source snapshots used by R114, and
`gpu/patches/` contains the corresponding patch series.

## Source and patch layout

- **metal2vulkan**: `third_party/metal2vulkan/` is the R114 commit `9eefd45` tree
  (based on upstream `ea3ae5c` plus the 48 patches in
  `gpu/patches/metal2vulkan/`). `third_party/metal2vulkan/Cargo.lock` is the lockfile
  from the R114 build (upstream `.gitignore` normally ignores `Cargo.lock`, so it is
  included explicitly here for dependency pinning).
- **reims-vgpu**: `third_party/reims-vgpu/` is the exact R114 source snapshot:
  upstream `abc5591f` after `gpu/patches/reims-vgpu/prepare.sh` (`android-as-linux.py`),
  patches `0001`–`0023`, patch `0028`, and the five-file worktree-local diagnostic delta
  in `gpu/patches/reims-vgpu-r114-diag.diff` (verified by tree diff). Patches
  `0024`–`0027` are retained in `gpu/patches/reims-vgpu/` as historical experiment patches
  but are **not** applied in the R114 snapshot or by the default R114 recipe; the recipe
  is defined in `gpu/r114-series.conf`.
- **Driver target**: `libadrenotools` and Mesa Turnip are listed in `gpu/sources.lock`
  as optional inputs for `scripts/build-gpu.sh driver`. They are **not** part of the
  R114 APK and are not vendored here; if you build or distribute a driver target, add
  the corresponding source and license texts for that build.

You can either use the vendored snapshots directly or let the project script fetch the
pinned upstream commits and re-apply the patch series:

```sh
mkdir -p work/src
cp -a third_party/metal2vulkan work/src/metal2vulkan
cp -a third_party/reims-vgpu work/src/reims-vgpu

# Alternative for both GPU sources (network required; uses gpu/r114-series.conf):
# - metal2vulkan: 48 patches 0001-0048 + pinned third_party/metal2vulkan/Cargo.lock
# - reims-vgpu: abc5591f + prepare.sh + patches 0001-0023 + 0028
#   + git apply gpu/patches/reims-vgpu-r114-diag.diff
# Patches 0024-0027 remain in gpu/patches/reims-vgpu/ but are not applied.
# scripts/gpu-sources.sh reims-vgpu metal2vulkan

## Verification scope and build limits

R115.1 verifies **GPU source preparation consistency** from a fresh clone of the public
repository: `scripts/gpu-sources.sh reims-vgpu metal2vulkan` reproduces the R114 source
snapshots file-for-file (excluding Git metadata and local R114 build cache), with the
expected `Cargo.lock` and diagnostic delta. This is a static source-preparation check, not
a claim that a full clean-host APK build or bit-for-bit reproducible build was performed.

`work/` and `build/` are local build directories and are ignored by Git.

## Build steps

Run from the repository root with the environment variables loaded:

```sh
# 1. Kernel
scripts/build.sh                       # -> build/android/ikernel

# 2. GPU host library, compile helper and iOS Metal bundle
#    (macOS + Xcode needed for the iOS bundle; see gpu/README.md)
scripts/build-gpu.sh

# 3. Guest components (macOS + Xcode / iPhoneOS SDK)
scripts/build-camera.sh                # -> build/camera
scripts/build-audio.sh                 # -> build/guest-audio
scripts/build-dns.sh                   # -> build/guest-dns
scripts/build-installer.sh             # -> build/guest-installer

# 4. Firmware preparation library (Go; Android)
scripts/build-fwprep.sh android        # -> build/android/fwprep

# 5. Android APK with your own signing key
CONF=app/standalone.properties scripts/build-apk.sh
```

`scripts/build-apk.sh` accepts signing overrides from the environment
(`SIGNING_STORE`, `SIGNING_ALIAS`, `SIGNING_STORE_PASS`, `SIGNING_KEY_PASS`) and identity
overrides such as `APPLICATION_ID`, `VERSION_CODE`, `VERSION_NAME`, `APK_NAME`. The
committed `app/standalone.properties` contains `CHANGE_ME` placeholders only — provide
your local secrets through the environment or a local untracked file.

`app/preview.properties` records the R114 / versionCode 378 internal preview identity
(`org.f18droid.panel.preview`, `0.1.0-alpha.1-preview-r114`) for correspondence with the
owner-verified build. Do not use the owner's private preview key; if you build with those
identity values, sign with your own test key.

### Installer icon build note

R114 used the upstream iDroid logo source when generating the guest `Install.app` icon.
Because the upstream `TRADEMARKS.md` reserves the iDroid picture, this public source tree
uses the F18droid-owned vector `assets/f18droid-installer-logo.svg` in
`scripts/build-installer.sh` and the updated layer names in `guest/share/icon.json`.
The Guest installer itself and its runtime behaviour are unchanged.

## Component-to-source map (R114 APK)

| APK component | Source in this repository | Build path |
| --- | --- | --- |
| `classes.dex`, resources | `app/src/`, `app/res/`, `app/AndroidManifest.xml` | `scripts/build-apk.sh` |
| `libikernel.so` | `kernel/`, `CMakeLists.txt` | `scripts/build.sh` |
| `libidroidpanel.so` | `app/jni/display.c` | `scripts/build-apk.sh` |
| `libidroidrelay.so` | `tools/display-relay.c` | `scripts/build-apk.sh` |
| `libgpuhost.so` | `gpu/host/` + `third_party/reims-vgpu` + `third_party/metal2vulkan` | `scripts/build-gpu.sh host` |
| `libreims_vgpu.so`, `libreims_vgpu_compile.so` | `third_party/reims-vgpu` (exact R114 snapshot) + `gpu/patches/reims-vgpu/` | `scripts/build-gpu.sh lib` |
| `assets/gpu/reims-graphics.bundle/*` | `third_party/reims-vgpu/guest/bundle` + `gpu/bundle/compat/` | `scripts/build-gpu.sh bundle` |
| `libfwprep.so` | `tools/fwprep/` | `scripts/build-fwprep.sh android` |
| `assets/camera/ISP.mediacapture` | `guest/camera/` | `scripts/build-camera.sh` |
| `assets/share/Payload/Install.app/*` | `guest/share/`, `guest/clipboard/`, `assets/f18droid-installer-logo.svg` | `scripts/build-installer.sh` |
| `assets/daemons/idroid-installd`, `idroid-dns` | `guest/installer/`, `guest/dns/` | `scripts/build-installer.sh`, `scripts/build-dns.sh` |
| `assets/LICENSE`, notices | `LICENSE`, `licenses/` | copied/generated during `scripts/build-apk.sh` |

## Dependency pinning and offline notes

- **Go**: versions in `tools/fwprep/go.mod` and `tools/fwprep/go.sum`; fetch with
  `go mod download`. Notices are in `licenses/GO-NOTICES.txt`.
- **Rust**: versions in `third_party/metal2vulkan/Cargo.lock` and
  `third_party/reims-vgpu/Cargo.lock`; fetch with `cargo fetch` using the toolchain files
  in each component. An SPDX license inventory is in `licenses/RUST-CRATES.md`.
- **GPU upstream pins**: `gpu/sources.lock` records `reims-vgpu`, `metal2vulkan`,
  `libadrenotools`, and `mesa` commits. Only the first two are used by the R114 APK.
- **No firmware**: no IPSW, rootfs, guest data or Apple system image is present in this
  repository.

## Tests

Some useful host tests (see upstream docs for the full set):

```sh
cd tools/fwprep && go test ./...
python3 -m unittest tests/host/test_device_profile.py tests/host/test_install_ipa_profiles.py
```

GPU and device tests require a compatible Android device and are described in
`gpu/README.md` and `docs/gpu/`. They are not run automatically by GitHub Actions in this
source repository.

## Scope note

The public-source verification for this repository is a **static completeness check**
(patch series, source snapshots, build inputs and license texts). It is not a complete
reproducible-build certification of the R114 APK. No APK is published in this
repository; see `KNOWN-ISSUES.md` for verification limits.