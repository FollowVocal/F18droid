#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4 independent Experimental Host build preflight.
# The spec requires 1207 < versionCode < 1213, but 1208-1212 are all recorded
# as used. Per owner instruction "存在冲突，停止并报告，不得擅自选择", this
# script refuses to select a versionCode and never builds an APK in this state.
# It also never calls production scripts/build-apk.sh and never touches build/apk.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
OUT="$ROOT/build/experimental/r117.1.4"
mkdir -p "$OUT/host" "$OUT/logs"

CONFLICT="historical versionCode evidence:
1208 = 0.1.116.10.8-gpu-repair (ios18-audit/r116.10.8/R116.10.8-DEVICE-B-RESULT.md)
1209 = 0.1.117.1-preview       (ios18-audit/r117.1.2/R117.1.2-APK-INTEGRITY.md)
1210 = 0.1.117.2-preview       (ios18-audit/r117.1.2.1/R117.1.2.1-Device B-FIELD-TEST.md)
1211 = 0.1.117.3-preview       (ios18-audit/r117.1.2.2/R117.1.2.2-APK-INTEGRITY.md)
1212 = 0.1.117.4-preview       (ios18-audit/r117.1.2.3/R117.1.2.3-Device B-ARBITRATION-RESULT.md)
1213 = 0.1.117.5-preview rollback (ios18-audit/r117.1.2.4, protected SHA-256)
DEV-A installed: 1207. Required range 1207 < experimental < 1213 has no free integer."

{
  echo "build_host_experimental=BLOCKED_VERSION_CODE_CONFLICT"
  echo "git_commit=$(git rev-parse HEAD)"
  echo "git_branch=$(git rev-parse --abbrev-ref HEAD)"
  echo "application_id=org.f18droid.panel.preview"
  echo "signing_cert_sha256_required=f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f"
  echo "version_name_required=r117.1.4-exp22g100"
  echo "target_sdk=33"
  echo "host_apk_built=no"
  echo "reason=1208-1212 all historically used; owner decision required"
} > "$OUT/logs/host-build-preflight.txt"
printf '%s\n' "$CONFLICT" >> "$OUT/logs/host-build-preflight.txt"

if [ -n "${EXPERIMENTAL_VERSION_CODE:-}" ]; then
  case "$EXPERIMENTAL_VERSION_CODE" in
    1208|1209|1210|1211|1212|1213)
      echo "build-host-experimental: BLOCKED: requested versionCode $EXPERIMENTAL_VERSION_CODE is already used" >&2
      exit 2 ;;
    *)
      echo "build-host-experimental: BLOCKED: versionCode $EXPERIMENTAL_VERSION_CODE is outside the approved range 1207 < code < 1213; owner decision required" >&2
      exit 3 ;;
  esac
fi

echo "build-host-experimental: BLOCKED_VERSION_CODE_CONFLICT (see $OUT/logs/host-build-preflight.txt)" >&2
exit 2