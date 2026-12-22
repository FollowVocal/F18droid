#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4A independent Experimental Host (1214) builder.
# Owner-approved identity: org.f18droid.panel.preview / 1214 / r117.1.4-exp22g100.
# Uses only isolated build/experimental/r117.1.4A paths. Never calls
# scripts/build-apk.sh and never touches build/apk, build/kernel-android,
# build/android/ikernel, app/preview.properties or the protected 1213 APK.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
OUT="$ROOT/build/experimental/r117.1.4A"
HOST="$OUT/host"
WORK="$OUT/host-build"
LOGS="$OUT/logs"
mkdir -p "$HOST" "$LOGS"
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
VERSION_CODE=1214
VERSION_NAME=r117.1.4-exp22g100
APK_NAME=F18droid-R117.1.4A-exp1214.apk
[ "$APPLICATION_ID" = "org.f18droid.panel.preview" ] || { echo "unexpected applicationId $APPLICATION_ID" >&2; exit 1; }
PROD_KERNEL_SHA=744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b
EXP_KERNEL_SHA=7b7dd23601cd61de9341b00deceed679cfaa667f9d3712e7a522618978d3cb97
ACTUAL_KERNEL_SHA=$(shasum -a 256 build/android/ikernel | awk '{print $1}')
[ "$ACTUAL_KERNEL_SHA" = "$PROD_KERNEL_SHA" ] || { echo "refusing: APK kernel is not the 1213 production kernel: $ACTUAL_KERNEL_SHA" >&2; exit 1; }
[ "$ACTUAL_KERNEL_SHA" != "$EXP_KERNEL_SHA" ] || { echo "refusing: experimental kernel must not be embedded in Host APK" >&2; exit 1; }

{
  echo "build_host_experimental=1214"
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
  echo "embedded_libikernel_sha256=$ACTUAL_KERNEL_SHA"
  echo "experimental_kernel_separate_sha256=$EXP_KERNEL_SHA"
  echo "source=app/src+experimental/host/java"
} > "$LOGS/host-1214-build-info.txt"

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
  > "$LOGS/host-1214-javac.log" 2>&1
# Verify the experimental host classes are really in the compiled output.
for c in ExperimentalEd25519 ExperimentalStrictJson ExperimentalToken ExperimentalBuildProfile \
         AuthorizationStore ExperimentalBluetoothGate ExperimentGenerationStore \
         ExperimentLogManager TransportShutdownController ExperimentSessionManager; do
  [ -f "$WORK/classes/dev/idroid/panel/$c.class" ] || { echo "missing compiled experimental class $c" >&2; exit 1; }
done
"$BT/d8" --lib "$JAR" --min-api 26 --output "$WORK/dex" $(find "$WORK/classes" -name '*.class') > "$LOGS/host-1214-d8.log" 2>&1
(cd "$WORK/dex" && zip -q -j ../stage/base.apk classes.dex)

# Native runtime libs: reuse the exact 1213 baseline libs, rebuild the two
# display pieces from current source, and keep libikernel.so as the production
# 1213 kernel (the Experimental Kernel stays a separate, undeployed artifact).
SRC_APK_LIB="$ROOT/../../../r117.1.2.4/work/r117.1.2.4-wifi-scan-budget-management/build/apk/lib/arm64-v8a"
cp "$SRC_APK_LIB"/*.so "$WORK/lib/arm64-v8a/"
cp build/android/ikernel "$WORK/lib/arm64-v8a/libikernel.so"
"$CC" -O2 -Wall -Wextra -shared -fPIC -o "$WORK/lib/arm64-v8a/libidroidpanel.so" app/jni/display.c \
  -landroid -lnativewindow -llog -ldl >> "$LOGS/host-1214-native.log" 2>&1
"$CC" -O2 -Wall -Wextra -fPIE -pie -o "$WORK/lib/arm64-v8a/libidroidrelay.so" tools/display-relay.c >> "$LOGS/host-1214-native.log" 2>&1
(cd "$WORK" && zip -q -r stage/base.apk lib/arm64-v8a)
if [ -d "$ROOT/../../../r117.1.2.4/work/r117.1.2.4-wifi-scan-budget-management/build/apk/assets" ]; then
  mkdir -p "$WORK/stage/assets"
  cp -R "$ROOT/../../../r117.1.2.4/work/r117.1.2.4-wifi-scan-budget-management/build/apk/assets/." "$WORK/stage/assets/"
  (cd "$WORK/stage" && zip -q -r base.apk assets)
else
  echo "missing 1213 baseline assets" >&2; exit 1
fi
"$BT/zipalign" -f 4 "$WORK/stage/base.apk" "$WORK/stage/aligned.apk"

KS="${SIGNING_STORE:?SIGNING_STORE required}"
KA="${SIGNING_ALIAS:-preview-test}"
KP="${SIGNING_STORE_PASS:?SIGNING_STORE_PASS required}"
KKP="${SIGNING_KEY_PASS:-$KP}"
[ -f "$KS" ] || { echo "missing keystore $KS" >&2; exit 1; }
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KP" --key-pass "pass:$KKP" --out "$HOST/$APK_NAME" "$WORK/stage/aligned.apk"
shasum -a 256 "$HOST/$APK_NAME" > "$HOST/$APK_NAME.sha256"
ls -l "$HOST/$APK_NAME"
echo "build-host-experimental: version $VERSION_NAME ($VERSION_CODE)"
