#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R118-D offline host tests for D93 GPU/Display profiles and D27 GPU/Display regressions
# (no Android device, no Vulkan GPU required).
set -eu
cd "$(dirname "$0")/.."
OUT=$(mktemp -d "${TMPDIR:-/tmp}/r118d-gpu-display.XXXXXX")
trap 'rm -rf "$OUT"' EXIT

CXX_HOST="${CXX_HOST:-c++}"
"${CC_HOST:-cc}" -std=c11 -Wall -Wextra -Werror tests/host/ApertureGeometryTest.c -lm \
  -o "$OUT/aperture-test"
"$OUT/aperture-test"

"$CXX_HOST" -std=gnu++20 -O2 -fno-exceptions -fno-rtti \
  tests/host/d93gpuprofiletest.cpp kernel/device_profile.cpp -o "$OUT/d93gpuprofiletest"
"$CXX_HOST" -std=c++17 -O2 \
  tests/host/reimsprofiletest.cpp -o "$OUT/reimsprofiletest"
"$CXX_HOST" -std=gnu++20 -O2 -fno-exceptions -fno-rtti \
  tests/host/identitytest.cpp kernel/identity.cpp kernel/device_profile.cpp -o "$OUT/identitytest"

"$OUT/d93gpuprofiletest"
"$OUT/reimsprofiletest"
"$OUT/identitytest"

javac --release 8 -Xlint:-options -d "$OUT" \
  app/src/dev/idroid/panel/PhoneDisplay.java \
  app/src/dev/idroid/panel/BootStats.java \
  app/src/dev/idroid/panel/DisplayMode.java \
  app/src/dev/idroid/panel/DisplaySetting.java \
  app/src/dev/idroid/panel/DisplayDefaults.java \
  app/src/dev/idroid/panel/NavigationInsets.java \
  tests/host/display-stubs/android/content/Context.java \
  tests/host/display-stubs/android/content/SharedPreferences.java \
  tests/host/display-stubs/dev/idroid/panel/Device.java \
  tests/android/PhoneDisplayTest.java \
  tests/host/DisplayDefaultsTest.java \
  tests/host/DisplaySettingTest.java \
  tests/host/DisplayModeTest.java \
  tests/host/NavigationLayoutTest.java
java -cp "$OUT" dev.idroid.panel.PhoneDisplayTest
java -cp "$OUT" dev.idroid.panel.DisplayDefaultsTest
java -cp "$OUT" dev.idroid.panel.DisplaySettingTest
java -cp "$OUT" dev.idroid.panel.DisplayModeTest
java -cp "$OUT" dev.idroid.panel.NavigationLayoutTest
