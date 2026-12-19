# Building F18droid

This document describes how the R116.5 / build 1171 source tree is organised and how to
build it locally with your own signing key. It is a build guide, not a claim that every
build is bit-for-bit reproducible across toolchains.

**Never commit a keystore, password, token, local path, device serial, or personal log.**
Use your own test key for local builds. The closed-alpha R116.5 preview signing key is
**not** included in this repository.

## Toolchains used for the R116.5 build

The R116.5 / build 1171 baseline was built with the following toolchain family (recorded
in the private R116.5 manifests):

- Android NDK `29.0.14206865`, Android SDK platform / build-tools around API 36–37
  (build-tools `36.0.0` was used for the recorded build), OpenJDK 21
- CMake, Ninja, Python 3, `patch`
- Go 1.27.x (`tools/fwprep/go.mod` / `go.sum` pin modules)
- Rust via `rustup`, nightly toolchain pinned in each component's `rust-toolchain.toml`
  (`third_party/metal2vulkan/rust-toolchain.toml` and
  `third_party/reims-vgpu/rust-toolchain.toml`), with target `aarch64-linux-android`
- macOS + Xcode 27.3 / iPhoneOS SDK 27.3 for guest components and the iOS Metal bundle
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

Ensure the Go binary directory is on `PATH` before running `scripts/build-apk.sh`; if
`go` is not found, the APK omits `libfwprep.so` and `assets/NOTICES.txt`.

## Getting the source

This repository is an official GitHub fork of `tiann/iDroid`; `origin` is the F18droid
repository and `upstream` is `tiann/iDroid`.

```sh
git clone https://github.com/FollowVocal/F18droid.git
cd F18droid
git remote add upstream https://github.com/tiann/iDroid.git
# Do not pull/merge upstream automatically: it would overwrite F18droid changes.
```

`main` contains the sanitized R116.5 / build 1171 source tree (public source tag
`r116.5`). `third_party/metal2vulkan/` and `third_party/reims-vgpu/` contain the exact
GPU source snapshots used by R116.5, and `gpu/patches/` contains the corresponding patch
series.

## Source and patch layout

- **metal2vulkan**: `third_party/metal2vulkan/` is the R116.5 commit `a1ab39e5d` tree
  (based on upstream `ea3ae5c` plus the 52 patches in
  `gpu/patches/metal2vulkan/`, including the R116.5 additions `0049`–`0052`:
  threadgroup pointer PHI, command waiter milestones, regression coverage and shader
  cache semantics version 2470). `third_party/metal2vulkan/Cargo.lock` is the lockfile
  from the R116.5 build (upstream `.gitignore` normally ignores `Cargo.lock`, so it is
  included explicitly here for dependency pinning).
- **reims-vgpu**: `third_party/reims-vgpu/` is the exact R116.5 source snapshot:
  upstream `abc5591f` after `gpu/patches/reims-vgpu/prepare.sh` (`android-as-linux.py`)
  and patches `0001`–`0030`, including the R116.5 additions `0029`–`0030`
  (#2768 metallib wrapper without `MDSZ`, #2840 viewport transform selector). The
  `vendor/qemu` content is the pinned submodule commit
  `cb715e98d789477d58aaf8c825466f86ceaa88ab` (unchanged from the R114 snapshot). The
  recipe is defined in `gpu/r116.5-series.conf`.
- **Driver target**: `libadrenotools` and Mesa Turnip are listed in `gpu/sources.lock`
  as optional inputs for `scripts/build-gpu.sh driver`. They are **not** part of the
  R116.5 APK and are not vendored here; if you build or distribute a driver target, add
  the corresponding source and license texts for that build.

You can either use the vendored snapshots directly or let the project script fetch the
pinned upstream commits and re-apply the patch series:

```sh
mkdir -p work/src
cp -a third_party/metal2vulkan work/src/metal2vulkan
cp -a third_party/reims-vgpu work/src/reims-vgpu

# Alternative for both GPU sources (network required; uses gpu/r116.5-series.conf):
# - metal2vulkan: 52 patches 0001-0052 + pinned third_party/metal2vulkan/Cargo.lock
# - reims-vgpu: abc5591f + prepare.sh + patches 0001-0030
#   + pinned third_party/reims-vgpu/Cargo.lock
# scripts/gpu-sources.sh reims-vgpu metal2vulkan
```

## Verification scope and build limits

R116.5 synchronises the public source with the frozen R116.5 / build 1171 baseline and
verifies **GPU source preparation consistency** from a fresh clone of the public
repository: `scripts/gpu-sources.sh reims-vgpu metal2vulkan` reproduces the R116.5
source snapshots file-for-file (excluding Git metadata and local build cache), with the
expected `Cargo.lock` files. R116.5-F also records a clean build from the public source
tree for source-consistency checking. That build is for verification only and must not
replace any owner-verified closed-alpha APK.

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
committed `app/standalone.properties` contains `CHANGE_ME` placeholders only and defaults
to the public alpha identity (`org.f18droid.panel`, versionCode `1171`,
`0.1.0-alpha.1`) — provide your local secrets through the environment or a local
untracked file.

`app/preview.properties` records the R116.5 / versionCode 1171 internal preview identity
(`org.f18droid.panel.preview`, `0.1.0-alpha.1-preview-r116.5b-candidate`) for
correspondence with the owner-verified closed-alpha build. Do not use the owner's private
preview key; if you build with those identity values, sign with your own test key.

### Installer icon build note

R114 used the upstream iDroid logo source when generating the guest `Install.app` icon.
Because the upstream `TRADEMARKS.md` reserves the iDroid picture, this public source tree
uses the F18droid-owned vector `assets/f18droid-installer-logo.svg` in
`scripts/build-installer.sh` and the updated layer names in `guest/share/icon.json`.
The Guest installer itself and its runtime behaviour are unchanged.

## Component-to-source map (R116.5 APK)

| APK component | Source in this repository | Build path |
| --- | --- | --- |
| `classes.dex`, resources | `app/src/`, `app/res/`, `app/AndroidManifest.xml` | `scripts/build-apk.sh` |
| `libikernel.so` | `kernel/`, `CMakeLists.txt` | `scripts/build.sh` |
| `libidroidpanel.so` | `app/jni/display.c` | `scripts/build-apk.sh` |
| `libidroidrelay.so` | `tools/display-relay.c` | `scripts/build-apk.sh` |
| `libgpuhost.so` | `gpu/host/` + `third_party/reims-vgpu` + `third_party/metal2vulkan` | `scripts/build-gpu.sh host` |
| `libreims_vgpu.so`, `libreims_vgpu_compile.so` | `third_party/reims-vgpu` (exact R116.5 snapshot) + `gpu/patches/reims-vgpu/` | `scripts/build-gpu.sh lib` |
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
  `libadrenotools`, and `mesa` commits. Only the first two are used by the R116.5 APK.
- **No firmware**: no IPSW, rootfs, guest data or Apple system image is present in this
  repository.

## Tests

Some useful host tests (see upstream docs for the full set):

```sh
cd tools/fwprep && go test ./...
python3 -m unittest tests/host/test_device_profile.py tests/host/test_install_ipa_profiles.py
```

GPU and device tests require a compatible Android device and are described in
`gpu/README.md`. The public source check does **not** claim device validation of the
merged GPU fixes; see `KNOWN-ISSUES.md` for the runtime-evidence limits.