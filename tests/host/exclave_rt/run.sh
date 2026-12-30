#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Host build + run for the production Exclave compatibility runtime and the
# trap 88 dispatcher. Usage: run.sh BUILD_DIR [none|address|undefined|thread]
set -euo pipefail
kit=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$kit/../../.." && pwd)
build_dir=${1:?usage: run.sh BUILD_DIR [none|address|undefined|thread]}
san=${2:-none}
flags=(-std=c++20 -O1 -g -Wall -Wextra -Wpedantic -Werror -pthread)
case "$san" in
  none) ;;
  address|undefined|thread) flags+=("-fsanitize=$san" -fno-omit-frame-pointer) ;;
  *) echo "unsupported sanitizer: $san" >&2; exit 2 ;;
esac
mkdir -p "$build_dir"
src="$repo/kernel/exclave_rt"
for t in runtime_test trap88_test silserver_test; do
  bin="$build_dir/$t-$san"
  "${CXX:-c++}" "${flags[@]}" -I "$src" "$src"/runtime.cpp "$src"/conclave.cpp "$src"/registry.cpp \
    "$src"/endpoint.cpp "$src"/memory.cpp "$src"/notification.cpp "$src"/trap88.cpp \
    "$src"/silserver.cpp \
    "$kit/$t.cpp" -o "$bin"
  "$bin"
done
