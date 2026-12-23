#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# R0200 F18droid 0.2.0-alpha.1 public test APK builder.
# Packages the production libikernel.so (byte-identical to the 1213 baseline),
# preserves the Experimental Kernel selection mechanism but ships NO experimental
# H4 kernel binary, embeds no owner/test key, and signs with the Preview cert.
set -eu
cd "$(dirname "$0")/.."
ROOT=$(pwd)
OUT="$ROOT/build/releases/v0.2.0-alpha.1"
WORK="$OUT/work"
LOGS="$OUT/logs"
mkdir -p "$OUT" "$LOGS"
APK_NAME=F18droid-0.2.0-alpha.1-preview.apk
VERSION_CODE=1222
VERSION_NAME=0.2.0-alpha.1
[ ! -e "$OUT/$APK_NAME" ] || { echo "refusing: release APK already exists: $OUT/$APK_NAME" >&2; exit 1; }

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
[ -d "$SDK/build-tools" ] || SDK="$HOME/dev/env/android-sdk"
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
[ "$APPLICATION_ID" = "org.f18droid.panel.preview" ] || { echo "unexpected applicationId $APPLICATION_ID" >&2; exit 1; }

BASE_LIB="$ROOT/../../../r117.1.2.4/work/r117.1.2.4-wifi-scan-budget-management/build/apk/lib/arm64-v8a"
BASE_ASSETS="$ROOT/../../../r117.1.2.4/work/r117.1.2.4-wifi-scan-budget-management/build/apk/assets"
PROD_KERNEL_SHA=744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b
ACTUAL_PROD_SHA=$(shasum -a 256 "$BASE_LIB/libikernel.so" | awk '{print $1}')
[ "$ACTUAL_PROD_SHA" = "$PROD_KERNEL_SHA" ] || { echo "refusing: baseline libikernel.so is not production: $ACTUAL_PROD_SHA" >&2; exit 1; }
[ -d "$BASE_ASSETS" ] || { echo "missing baseline assets" >&2; exit 1; }

ABH=experimental/host/java/dev/idroid/panel/ApprovedBuildHashes.java
grep -q "VERSION_CODE = 1222;" "$ABH" || { echo "ApprovedBuildHashes VERSION_CODE != 1222" >&2; exit 1; }
grep -q 'VERSION_NAME = "0.2.0-alpha.1";' "$ABH" || { echo "ApprovedBuildHashes VERSION_NAME mismatch" >&2; exit 1; }
grep -q "TEST_KEY_BUILD = false;" "$ABH" || { echo "TEST_KEY_BUILD not false" >&2; exit 1; }
grep -q "OWNER_KEY_CONFIGURED = false;" "$ABH" || { echo "OWNER_KEY_CONFIGURED not false" >&2; exit 1; }
grep -q "PRODUCTION_H4_GATE = false;" "$ABH" || { echo "PRODUCTION_H4_GATE not false" >&2; exit 1; }
grep -q "EXPERIMENTAL_H4_DEFAULT = false;" "$ABH" || { echo "EXPERIMENTAL_H4_DEFAULT not false" >&2; exit 1; }
grep -q 'AUTHORIZATION_PUBLIC_KEY_HEX = "";' "$ABH" || { echo "authorization public key not empty" >&2; exit 1; }
grep -q 'TEST_DEPLOYMENT_PUBLIC_KEY_HEX = "";' "$ABH" || { echo "test deployment public key not empty" >&2; exit 1; }

KS="${SIGNING_STORE:?SIGNING_STORE required}"
KA="${SIGNING_ALIAS:-preview-test}"
KP="${SIGNING_STORE_PASS:?SIGNING_STORE_PASS required}"
KKP="${SIGNING_KEY_PASS:-$KP}"
[ -f "$KS" ] || { echo "missing keystore $KS" >&2; exit 1; }
CERT_SHA=$(keytool -list -v -keystore "$KS" -storepass "$KP" -alias "$KA" 2>/dev/null | awk -F': ' '/SHA256:/{gsub(/:/,"",$2); print tolower($2); exit}')
[ "$CERT_SHA" = "f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f" ] || {
  echo "refusing: Preview certificate mismatch: $CERT_SHA" >&2; exit 1; }

{
  echo "build=r0200-wifi-release"
  echo "version_code=$VERSION_CODE"
  echo "version_name=$VERSION_NAME"
  echo "apk_name=$APK_NAME"
  echo "git_commit=$(git rev-parse HEAD)"
  echo "git_branch=$(git rev-parse --abbrev-ref HEAD)"
  echo "application_id=$APPLICATION_ID"
  echo "sdk=$SDK"
  echo "build_tools=$BT"
  echo "android_jar=$JAR"
  echo "javac=$(javac -version 2>&1)"
  echo "embedded_libikernel_sha256=$ACTUAL_PROD_SHA"
  echo "preview_cert_sha256=$CERT_SHA"
  echo "owner_key_configured=false"
  echo "test_key_build=false"
  echo "production_h4_gate=false"
  echo "experimental_h4_default=false"
  echo "experimental_kernel_packaged=false"
} > "$LOGS/build-info.txt"

rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/gen" "$WORK/res-src" "$WORK/stage" "$WORK/lib/arm64-v8a"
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
  > "$LOGS/javac.log" 2>&1
"$BT/d8" --lib "$JAR" --min-api 26 --output "$WORK/dex" $(find "$WORK/classes" -name '*.class') > "$LOGS/d8.log" 2>&1
(cd "$WORK/dex" && zip -q -j ../stage/base.apk classes.dex)
cp "$WORK/dex/classes.dex" "$LOGS/classes.dex"

cp "$BASE_LIB"/*.so "$WORK/lib/arm64-v8a/"
cp "$BASE_LIB/libikernel.so" "$WORK/lib/arm64-v8a/libikernel.so"
rm -f "$WORK/lib/arm64-v8a/libikernel_exp22g100.so"
"$CC" -O2 -Wall -Wextra -shared -fPIC -o "$WORK/lib/arm64-v8a/libidroidpanel.so" app/jni/display.c \
  -landroid -lnativewindow -llog -ldl >> "$LOGS/native.log" 2>&1
"$CC" -O2 -Wall -Wextra -fPIE -pie -o "$WORK/lib/arm64-v8a/libidroidrelay.so" tools/display-relay.c >> "$LOGS/native.log" 2>&1
(cd "$WORK" && zip -q -r stage/base.apk lib/arm64-v8a)
mkdir -p "$WORK/stage/assets"
cp -R "$BASE_ASSETS/." "$WORK/stage/assets/"
(cd "$WORK/stage" && zip -q -r base.apk assets)
"$BT/zipalign" -f 4 "$WORK/stage/base.apk" "$WORK/stage/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KP" --key-pass "pass:$KKP" --out "$OUT/$APK_NAME" "$WORK/stage/aligned.apk"
shasum -a 256 "$OUT/$APK_NAME" > "$OUT/$APK_NAME.sha256"
ls -l "$OUT/$APK_NAME"
echo "build-r0200-wifi-release: version $VERSION_NAME ($VERSION_CODE)"
cat "$OUT/$APK_NAME.sha256"