#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4C independent Experimental Host builder (1216, versionName r117.1.4C-exp22g100).
# Packages BOTH libikernel.so (exact production 744c82eb...) and the independent
# libikernel_exp22g100.so. Uses Preview signing cert; never calls scripts/build-apk.sh.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
OUT="$ROOT/build/experimental/r117.1.4C"
HOST="$OUT/host"
WORK="$OUT/host-build"
LOGS="$OUT/logs"
mkdir -p "$HOST" "$LOGS" "$OUT/manifest"
rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/gen" "$WORK/res-src" "$WORK/stage" "$WORK/lib/arm64-v8a"

SDK="${ANDROID_HOME:-$HOME/dev/env/android-sdk}"
[ -d "$SDK/build-tools" ] || SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
JAR="$SDK/platforms/android-36/android.jar"
[ -f "$JAR" ] || JAR="$(ls "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
NDK="${ANDROID_NDK:-$HOME/dev/env/android-sdk/ndk/29.0.14206865}"
CC="$NDK/toolchains/llvm/prebuilt/$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)/bin/aarch64-linux-android29-clang"

CONF="app/preview.properties"
conf() { sed -n "s/^$1=//p" "$CONF" | head -1; }
APP_NAME=$(conf APP_NAME)
APPLICATION_ID=$(conf APPLICATION_ID)
APP_ICON=$(conf APP_ICON)
VERSION_CODE=1216
VERSION_NAME=r117.1.4C-exp22g100
APK_NAME=F18droid-R117.1.4C-exp1216.apk
[ "$APPLICATION_ID" = "org.f18droid.panel.preview" ] || { echo "unexpected applicationId $APPLICATION_ID" >&2; exit 1; }
if find "$ROOT/../../.." -maxdepth 6 -name '*1216*.apk' 2>/dev/null | grep -q .; then
  echo "refusing: APK artifact 1216 already exists in workspace" >&2
  find "$ROOT/../../.." -maxdepth 6 -name '*1216*.apk' 2>/dev/null | head -20 >&2
  exit 1
fi
if grep -R "1216" app/*.properties 2>/dev/null | grep -q .; then
  echo "refusing: versionCode 1216 already occupied in properties" >&2
  exit 1
fi

BASE_LIB="$ROOT/../../../r117.1.2.4/work/r117.1.2.4-wifi-scan-budget-management/build/apk/lib/arm64-v8a"
BASE_ASSETS="$ROOT/../../../r117.1.2.4/work/r117.1.2.4-wifi-scan-budget-management/build/apk/assets"
PROD_KERNEL_SHA=744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b
ACTUAL_PROD_SHA=$(shasum -a 256 "$BASE_LIB/libikernel.so" | awk '{print $1}')
[ "$ACTUAL_PROD_SHA" = "$PROD_KERNEL_SHA" ] || { echo "refusing: baseline libikernel.so is not production: $ACTUAL_PROD_SHA" >&2; exit 1; }
EXP_BIN="$OUT/kernel/ikernel-22g100-exp"
[ -f "$EXP_BIN" ] || { echo "missing experimental kernel: $EXP_BIN" >&2; exit 1; }
EXP_KERNEL_SHA=$(shasum -a 256 "$EXP_BIN" | awk '{print $1}')
[ "$EXP_KERNEL_SHA" != "$PROD_KERNEL_SHA" ] || { echo "refusing: experimental kernel equals production" >&2; exit 1; }

# Embed compiled-in approved kernel hashes before javac.
python3 - "$ROOT/experimental/host/java/dev/idroid/panel/ApprovedBuildHashes.java" "$EXP_KERNEL_SHA" <<'PY'
import sys,re
p,sha=sys.argv[1],sys.argv[2]
s=open(p).read()
s=re.sub(r'EXPERIMENTAL_KERNEL_SHA256 =\s*\n?\s*"[0-9a-f]{64}";',
         'EXPERIMENTAL_KERNEL_SHA256 =\n            "%s";' % sha, s)
open(p,'w').write(s)
PY

{
  echo "build_host_r117_1_4c=1216"
  echo "git_commit=$(git rev-parse HEAD)"
  echo "git_branch=$(git rev-parse --abbrev-ref HEAD)"
  echo "application_id=$APPLICATION_ID"
  echo "version_code=$VERSION_CODE"
  echo "version_name=$VERSION_NAME"
  echo "target_sdk=33"
  echo "sdk=$SDK"
  echo "build_tools=$BT"
  echo "android_jar=$JAR"
  echo "ndk=$NDK"
  echo "javac=$(javac -version 2>&1)"
  echo "embedded_libikernel_sha256=$ACTUAL_PROD_SHA"
  echo "embedded_libikernel_exp22g100_sha256=$EXP_KERNEL_SHA"
  echo "source=app/src+experimental/host/java"
} > "$LOGS/host-1216-build-info.txt"

cp -R app/res/. "$WORK/res-src/"
subst() { sed -e "s|\${APPLICATION_ID}|$APPLICATION_ID|g" -e "s|\${APP_NAME}|$APP_NAME|g" -e "s|\${APP_ICON}|$APP_ICON|g" "$1" > "$2"; }
subst app/AndroidManifest.xml "$WORK/AndroidManifest.xml"
subst app/res/xml/shortcuts.xml "$WORK/res-src/xml/shortcuts.xml"
subst app/res/xml/shortcuts_classic.xml "$WORK/res-src/xml/shortcuts_classic.xml"
"$BT/aapt2" compile --dir "$WORK/res-src" -o "$WORK/res.zip"
"$BT/aapt2" link --debug-mode -o "$WORK/stage/base.apk" -I "$JAR" --manifest "$WORK/AndroidManifest.xml" --java "$WORK/gen" \
  --rename-manifest-package "$APPLICATION_ID" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$WORK/res.zip"

javac --release 8 -Xlint:-options -cp "$JAR" -d "$WORK/classes" \
  $(find app/src experimental/host/java "$WORK/gen" -name '*.java') \
  > "$LOGS/host-1216-javac.log" 2>&1
for c in ExperimentalEd25519 ExperimentalStrictJson ExperimentalToken ExperimentalBuildProfile \
         AuthorizationStore ExperimentalBluetoothGate ExperimentGenerationStore \
         ExperimentLogManager TransportShutdownController ExperimentSessionManager \
         KernelSelectionPolicy HostRuntimeHash GuestIdentity ExperimentalIntegrationController \
         ApprovedBuildHashes; do
  [ -f "$WORK/classes/dev/idroid/panel/$c.class" ] || { echo "missing compiled class $c" >&2; exit 1; }
done
"$BT/d8" --lib "$JAR" --min-api 26 --output "$WORK/dex" $(find "$WORK/classes" -name '*.class') > "$LOGS/host-1216-d8.log" 2>&1
(cd "$WORK/dex" && zip -q -j ../stage/base.apk classes.dex)

# Native libs: exact 1213 baseline libs + production kernel; add independent
# Experimental kernel under its own name; never replace libikernel.so.
cp "$BASE_LIB"/*.so "$WORK/lib/arm64-v8a/"
cp "$BASE_LIB/libikernel.so" "$WORK/lib/arm64-v8a/libikernel.so"
cp "$EXP_BIN" "$WORK/lib/arm64-v8a/libikernel_exp22g100.so"
"$CC" -O2 -Wall -Wextra -shared -fPIC -o "$WORK/lib/arm64-v8a/libidroidpanel.so" app/jni/display.c \
  -landroid -lnativewindow -llog -ldl >> "$LOGS/host-1216-native.log" 2>&1
"$CC" -O2 -Wall -Wextra -fPIE -pie -o "$WORK/lib/arm64-v8a/libidroidrelay.so" tools/display-relay.c >> "$LOGS/host-1216-native.log" 2>&1
(cd "$WORK" && zip -q -r stage/base.apk lib/arm64-v8a)
[ -d "$BASE_ASSETS" ] || { echo "missing 1213 baseline assets" >&2; exit 1; }
mkdir -p "$WORK/stage/assets"
cp -R "$BASE_ASSETS/." "$WORK/stage/assets/"
(cd "$WORK/stage" && zip -q -r base.apk assets)
"$BT/zipalign" -f 4 "$WORK/stage/base.apk" "$WORK/stage/aligned.apk"

KS="${SIGNING_STORE:?SIGNING_STORE required}"
KA="${SIGNING_ALIAS:-preview-test}"
KP="${SIGNING_STORE_PASS:?SIGNING_STORE_PASS required}"
KKP="${SIGNING_KEY_PASS:-$KP}"
[ -f "$KS" ] || { echo "missing keystore $KS" >&2; exit 1; }
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KP" --key-pass "pass:$KKP" --out "$HOST/$APK_NAME" "$WORK/stage/aligned.apk"
shasum -a 256 "$HOST/$APK_NAME" > "$HOST/$APK_NAME.sha256"
HOST_SHA=$(awk '{print $1}' "$HOST/$APK_NAME.sha256")

# Final manifest binds the real Host APK SHA and the independent experimental kernel SHA.
python3 - "$OUT" "$EXP_KERNEL_SHA" "$HOST_SHA" <<'PY'
import json,os,sys
out,ksha,hsha=sys.argv[1:4]
m={
 "experimental": True,
 "target_machine": "iPhone14,7",
 "target_os_build": "22G100",
 "target_darwin": "24.6.0",
 "kernel_sha256": ksha,
 "host_sha256": hsha,
 "production_h4_gate": False,
 "experimental_h4_default": False,
 "token_required": True,
}
text=json.dumps(m, indent=2)+"\n"
for name in ("kernel-manifest-exp.json","host-manifest-exp.json"):
    open(os.path.join(out,"manifest",name),"w").write(text)
PY
shasum -a 256 "$OUT/manifest/kernel-manifest-exp.json" > "$OUT/manifest/manifest.sha256"
ls -l "$HOST/$APK_NAME"
echo "build-r117-1-4c-host: version $VERSION_NAME ($VERSION_CODE)"
cat "$HOST/$APK_NAME.sha256"