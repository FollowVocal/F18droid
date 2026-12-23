#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4C isolated Experimental22G100 kernel build. Never calls scripts/build.sh
# and never touches production build/android or build/kernel-android outputs.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
OUT="$ROOT/build/experimental/r117.1.4C"
mkdir -p "$OUT/kernel" "$OUT/logs" "$OUT/manifest"
NDK="${ANDROID_NDK:-$HOME/dev/env/android-sdk/ndk/29.0.14206865}"
[ -d "$NDK" ] || { echo "NDK not found: $NDK" >&2; exit 1; }
CMAKE="${ANDROID_CMAKE:-$HOME/dev/env/android-sdk/cmake/3.22.1/bin/cmake}"
[ -x "$CMAKE" ] || CMAKE=$(command -v cmake || true)
[ -n "$CMAKE" ] && [ -x "$CMAKE" ] || { echo "cmake not found" >&2; exit 1; }
NINJA="${ANDROID_NINJA:-$HOME/dev/env/android-sdk/cmake/3.22.1/bin/ninja}"
[ -x "$NINJA" ] || NINJA=$(command -v ninja || true)
[ -n "$NINJA" ] && [ -x "$NINJA" ] || { echo "ninja not found" >&2; exit 1; }
case "$OUT" in "$ROOT/build/experimental/r117.1.4C") ;; *) echo "unexpected output path" >&2; exit 1;; esac

unset CFLAGS CPPFLAGS CXXFLAGS LDFLAGS
export PATH="$(dirname "$NINJA"):$PATH"
BUILD_DIR="$OUT/kernel-build"
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR"

{
  echo "build_kernel_r117_1_4c=1"
  echo "git_commit=$(git rev-parse HEAD)"
  echo "git_branch=$(git rev-parse --abbrev-ref HEAD)"
  echo "ndk=$NDK"
  echo "cmake=$CMAKE"
  echo "ninja=$NINJA"
  echo "target=ikernel-22g100-exp"
  echo "source=experimental/kernel/CMakeLists.txt"
  echo "flags=IDROID_EXPERIMENTAL_BUILD=1 IDROID_EXPERIMENTAL_PROFILE=Experimental22G100"
  echo "production_h4_gate=false"
  echo "transport_default=closed"
  echo "output_dir=$OUT"
} > "$OUT/logs/kernel-build-info.txt"

"$CMAKE" -S experimental/kernel -B "$BUILD_DIR" -G Ninja \
  -DCMAKE_BUILD_TYPE=RelWithDebInfo \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 \
  > "$OUT/logs/kernel-configure.log" 2>&1
"$CMAKE" --build "$BUILD_DIR" -j4 > "$OUT/logs/kernel-build.log" 2>&1

cp "$BUILD_DIR/ikernel-22g100-exp" "$OUT/kernel/ikernel-22g100-exp"
chmod 755 "$OUT/kernel/ikernel-22g100-exp"
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum "$OUT/kernel/ikernel-22g100-exp" > "$OUT/logs/kernel.sha256"
else
  shasum -a 256 "$OUT/kernel/ikernel-22g100-exp" > "$OUT/logs/kernel.sha256"
fi
{
  echo "target_output=$OUT/kernel/ikernel-22g100-exp"
  cat "$OUT/logs/kernel.sha256"
  for cc in "$NDK"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android33-clang++; do
    [ -x "$cc" ] && { echo "compiler=$cc"; "$cc" --version | head -2; break; }
  done
  for re in "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
    [ -x "$re" ] && { echo "readelf=$re"; "$re" -h "$OUT/kernel/ikernel-22g100-exp" | grep -E 'Class:|Type:|Machine:'; break; }
  done
} >> "$OUT/logs/kernel-build-info.txt"
echo "build-r117-1-4c-kernel: OK $OUT/kernel/ikernel-22g100-exp"
cat "$OUT/logs/kernel.sha256"