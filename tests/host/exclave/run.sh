#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
kit=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$kit/../../.." && pwd)
build_dir=${1:?usage: run.sh BUILD_DIR [none|address|undefined|thread] [FIX04.1_LOG]}
sanitizer=${2:-none}
flags=(-std=c++20 -O1 -g -Wall -Wextra -Wpedantic -Werror -pthread)
case "$sanitizer" in
  none) ;;
  address|undefined|thread) flags+=("-fsanitize=$sanitizer" -fno-omit-frame-pointer) ;;
  *) echo "unsupported sanitizer: $sanitizer" >&2; exit 2 ;;
esac
mkdir -p "$build_dir"
bin="$build_dir/exclave_host_test-$sanitizer"
src="$repo/kernel/exclave"
"${CXX:-c++}" "${flags[@]}" -I "$src" "$src/runtime.cpp" "$src/conclave.cpp" \
  "$src/services.cpp" "$src/transport.cpp" "$src/resources.cpp" "$kit/runtime_test.cpp" -o "$bin"
"$bin" "${@:3}"
