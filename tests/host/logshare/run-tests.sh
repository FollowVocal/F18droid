#!/bin/sh
# R116.10 log naming host tests (macOS/Linux, no device, no ADB).
set -eu
cd "$(dirname "$0")/../../.."
OUT=build/host/logshare/classes
rm -rf "$OUT"
mkdir -p "$OUT"
javac --release 8 -Xlint:-options -d "$OUT" \
  $(find tests/host/logshare/stubs -name '*.java') \
  app/src/dev/idroid/panel/LogShare.java \
  tests/host/logshare/LogShareNamingTest.java
java -cp "$OUT" dev.idroid.panel.LogShareNamingTest
python3 -m unittest -v tests/host/test_log_archive_compat.py