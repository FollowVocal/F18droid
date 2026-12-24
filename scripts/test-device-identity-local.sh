#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Offline HOST MOCK test runner for R117.5 device identity (no adb, no device).
set -e
cd "$(dirname "$0")/.."
WS_ROOT="$(cd ../../../.. && pwd)"
mkdir -p build/host
CXX_HOST="${CXX_HOST:-c++}"
"$CXX_HOST" -std=gnu++20 -O2 -fno-exceptions -fno-rtti \
  tests/host/deviceidentitytest.cpp kernel/device_id.cpp kernel/device_profile.cpp \
  kernel/device_identity.cpp kernel/identity.cpp kernel/log.cpp \
  -o build/host/deviceidentitytest
./build/host/deviceidentitytest
export PATH="$WS_ROOT/toolchain/go/bin:$PATH" 2>/dev/null || true
if command -v go >/dev/null 2>&1; then
  (cd tools/fwprep && GOMODCACHE="$WS_ROOT/toolchain/gopath/mod" GOPROXY=off GOSUMDB=off GOTOOLCHAIN=local \
    go test -count=1 -run TestR1175IdentityMatrix -v .)
else
  echo "go toolchain not found; skipping Go identity matrix" >&2
fi
