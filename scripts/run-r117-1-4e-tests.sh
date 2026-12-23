#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4E offline audit test runner. No device, adb, install, deploy, or network.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
OUT="$ROOT/build/experimental/r117.1.4E/tests"
LOGS="$ROOT/build/experimental/r117.1.4E/logs"
mkdir -p "$OUT" "$LOGS"

echo "[1/4] C++ kernel-side offline tests"
clang++ -std=c++20 -Wall -Wextra -O1 -DIDROID_EXPERIMENTAL_TEST \
  experimental/tests/experimental_tests.cpp \
  experimental/kernel/build_profile.cpp experimental/kernel/sha512.cpp \
  experimental/kernel/sha256.cpp experimental/kernel/ed25519.cpp \
  experimental/kernel/token.cpp experimental/kernel/authorization.cpp \
  experimental/kernel/manifest.cpp experimental/kernel/transport.cpp \
  experimental/kernel/hci_fail_closed.cpp experimental/kernel/runtime.cpp \
  experimental/kernel/experimental_arguments.cpp experimental/kernel/nonce_store.cpp \
  -I experimental/kernel -o "$OUT/experimental_tests_bin" \
  > "$LOGS/cpp-tests-compile.log" 2>&1
"$OUT/experimental_tests_bin" experimental/tests/fixtures > "$LOGS/cpp-tests.log" 2>&1
tail -1 "$LOGS/cpp-tests.log"

echo "[2/4] Java existing Host tests"
rm -rf "$OUT/host-classes"
mkdir -p "$OUT/host-classes"
javac --release 8 -nowarn -d "$OUT/host-classes" \
  app/src/dev/idroid/panel/BluetoothBuildProfileRules.java \
  experimental/host/java/dev/idroid/panel/*.java \
  experimental/tests/ExperimentalHostTests.java \
  experimental/tests/R11714CTests.java \
  experimental/tests/R11714ETests.java > "$LOGS/host-tests-compile.log" 2>&1
java -cp "$OUT/host-classes" dev.idroid.panel.ExperimentalHostTests experimental/tests/fixtures \
  > "$LOGS/host-existing-tests.log" 2>&1
tail -1 "$LOGS/host-existing-tests.log"

echo "[3/4] Java R117.1.4C regression tests"
java -cp "$OUT/host-classes" dev.idroid.panel.R11714CTests experimental/tests/fixtures \
  > "$LOGS/host-r11714c-tests.log" 2>&1
tail -1 "$LOGS/host-r11714c-tests.log"

echo "[4/4] Java R117.1.4E trust/deployment audit tests"
java -cp "$OUT/host-classes" dev.idroid.panel.R11714ETests experimental/tests/fixtures \
  > "$LOGS/host-r11714e-tests.log" 2>&1
tail -1 "$LOGS/host-r11714e-tests.log"
echo "run-r117-1-4e-tests: OK"