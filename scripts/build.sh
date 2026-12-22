#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds ikernel for Android arm64 into a dedicated build/kernel-android
# directory, installs the verified binary at build/android/ikernel for
# build-apk.sh, and records a build manifest.
#
# The Swap build options are declared in kernel/swap-build-config.cmake and
# compiled through target_compile_definitions().  They are intentionally not
# read from environment variables: the previous SWAP_PACE/SWAP_DETAIL shell
# logic treated SWAP_PACE=0 as enabled and let rebuilt kernels drift from the
# last verified configuration.
set -e
cd "$(dirname "$0")/.."
NDK="${ANDROID_NDK:-$HOME/dev/env/android-sdk/ndk/29.0.14206865}"
[ -d "$NDK" ] || { echo "build.sh: NDK not found: $NDK (set ANDROID_NDK)" >&2; exit 1; }

# Do not inherit compiler flags from the caller's environment: the Swap macros
# must come only from kernel/swap-build-config.cmake.
unset CFLAGS CPPFLAGS CXXFLAGS LDFLAGS
GPU_SRC="${IDROID_GPU_SRC:-work/src}"
BUILD_DIR=build/kernel-android

# Only remove the dedicated kernel build directory.  build/android also holds
# other components' outputs (for example build/android/fwprep), so it must not
# be removed here.
rm -rf "$BUILD_DIR"
# Opt-in build-privacy prefix map (R116.9-B scheme, R116.10 opt-in integration):
# keep compiler debug/source, generated-file and toolchain paths out of the host checkout.
SRC_PREFIX_MAP=""
if [ "${IDROID_PRIVACY_BUILD:-0}" = 1 ]; then
  TOOL_ROOT=$(cd "$NDK/.." && pwd)
  SRC_PREFIX_MAP="-ffile-prefix-map=$TOOL_ROOT=/toolchain -ffile-prefix-map=$NDK=/ndk -ffile-prefix-map=$PWD=/idroid"
fi
cmake -S . -B "$BUILD_DIR" -G Ninja -DCMAKE_BUILD_TYPE=RelWithDebInfo \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 \
  "-DCMAKE_C_FLAGS=$SRC_PREFIX_MAP" "-DCMAKE_CXX_FLAGS=$SRC_PREFIX_MAP" \
  ${SRC_PREFIX_MAP:+"-DCMAKE_ASM_FLAGS=$SRC_PREFIX_MAP"}
cmake --build "$BUILD_DIR"

LLVM_NM=""
for candidate in "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-nm; do
  if [ -x "$candidate" ]; then
    LLVM_NM=$candidate
    break
  fi
done
[ -n "$LLVM_NM" ] || { echo "build.sh: llvm-nm not found under $NDK" >&2; exit 1; }

# Install only the kernel binary; preserve everything else in build/android.
mkdir -p build/android
cp "$BUILD_DIR/ikernel" build/android/ikernel

# Verify the macros actually present in the compile command and binary, check
# the installed copy and component provenance, then record a manifest that
# build-apk.sh checks before packaging.
python3 scripts/verify-kernel-build.py --build-dir "$BUILD_DIR" --source . \
  --installed-kernel build/android/ikernel --gpu-src "$GPU_SRC" \
  --android-ndk "$NDK" --llvm-nm "$LLVM_NM" --write-manifest
