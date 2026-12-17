#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds ikernel for Android arm64 into build/android.
set -e
cd "$(dirname "$0")/.."
NDK="${ANDROID_NDK:-$HOME/dev/env/android-sdk/ndk/29.0.14206865}"
EXTRA_CXX=""
[ -n "$SWAP_PACE" ] && EXTRA_CXX="$EXTRA_CXX -DSWAP_PACE_EXPERIMENT=1"
[ "$SWAP_DETAIL" = "0" ] && EXTRA_CXX="$EXTRA_CXX -DSWAP_DIAG_DETAIL=0"
EXTRA_CXX="$(echo $EXTRA_CXX)"
cmake -S . -B build/android -G Ninja -DCMAKE_BUILD_TYPE=RelWithDebInfo \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 \
  -DCMAKE_CXX_FLAGS="$EXTRA_CXX" >/dev/null
cmake --build build/android
