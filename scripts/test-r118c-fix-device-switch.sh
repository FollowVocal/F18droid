#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R118-C-FIX offline host tests for async device switching and panel probing (no Android/device).
set -eu
cd "$(dirname "$0")/.."
OUT=$(mktemp -d "${TMPDIR:-/tmp}/r118c-fix-device-switch.XXXXXX")
trap 'rm -rf "$OUT"' EXIT
javac --release 8 -Xlint:-options -d "$OUT" \
  app/src/dev/idroid/panel/PanelProbe.java \
  app/src/dev/idroid/panel/PanelProbeResult.java \
  app/src/dev/idroid/panel/PanelProbeException.java \
  app/src/dev/idroid/panel/DeviceSwitchFlow.java \
  app/src/dev/idroid/panel/FirmwareSwitchGate.java \
  app/src/dev/idroid/panel/DisplaySocketName.java \
  app/src/dev/idroid/panel/DeviceSwitchCoordinator.java \
  app/src/dev/idroid/panel/Device.java \
  app/src/dev/idroid/panel/PhoneDisplay.java \
  app/src/dev/idroid/panel/NavigationInsets.java \
  $(find tests/host/device-switch -name '*.java') \
  $(find tests/host/device-selection -name '*.java')
java -cp "$OUT" dev.idroid.panel.PanelProbeTest
java -cp "$OUT" dev.idroid.panel.DeviceSwitchTest
java -cp "$OUT" dev.idroid.panel.DeviceSwitchCoordinatorTest
java -cp "$OUT" dev.idroid.panel.KernelSwitchResultTest
java -cp "$OUT" dev.idroid.panel.FirmwareSwitchGateTest
java -cp "$OUT" dev.idroid.panel.DeviceSelectionPersistenceTest
java -cp "$OUT" dev.idroid.panel.DeviceSelectionTest
python3 tests/android/test_device_switch_fix.py
