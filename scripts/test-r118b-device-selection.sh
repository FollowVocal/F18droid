#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R118-B offline host test for App Device selection (no Android build, no device).
set -eu
cd "$(dirname "$0")/.."
OUT=$(mktemp -d "${TMPDIR:-/tmp}/r118b-device-selection.XXXXXX")
trap 'rm -rf "$OUT"' EXIT
javac --release 8 -Xlint:-options -d "$OUT" \
  app/src/dev/idroid/panel/Device.java \
  app/src/dev/idroid/panel/PhoneDisplay.java \
  app/src/dev/idroid/panel/NavigationInsets.java \
  $(find tests/host/device-selection -name '*.java')
java -cp "$OUT" dev.idroid.panel.DeviceSelectionTest
