#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds the Android app (app/) into build/apk/idroid.apk with the SDK's command line
# tools (no Gradle). The app carries ikernel (build/android/ikernel, scripts/build.sh) as
# a native library: the one place in a package an app may execute a file from.
# Debuggable, so that run-as can put the firmware into its data directory.
set -e
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-$HOME/dev/env/android-sdk}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
JAR="$SDK/platforms/android-36/android.jar"
[ -f "$JAR" ] || JAR="$(ls "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
O=build/apk
# The version/name/APK name are centralized in app/standalone.properties (or the properties
# file CONF names); env vars override.
CONF="${CONF:-app/standalone.properties}"
[ -f "$CONF" ] || { echo "build-apk.sh: missing $CONF" >&2; exit 1; }
conf() { sed -n "s/^$1=//p" "$CONF" | head -1; }
PROJECT_NAME="${PROJECT_NAME:-$(conf PROJECT_NAME)}"; PROJECT_NAME="${PROJECT_NAME:-F18droid}"
APPLICATION_ID="${APPLICATION_ID:-$(conf APPLICATION_ID)}"
APP_NAME="${APP_NAME:-$(conf APP_NAME)}"
APP_ICON="${APP_ICON:-$(conf APP_ICON)}"
if [ -z "$VERSION_NAME" ]; then
  VERSION_NAME="$(conf VERSION_NAME)"
  [ -n "$VERSION_NAME" ] || VERSION_NAME="$(git describe --tags --match 'v[0-9]*' --dirty 2>/dev/null | sed 's/^v//')"
  [ -n "$VERSION_NAME" ] || { VERSION_NAME=0.0-unknown; echo "build-apk.sh: no git tag: version $VERSION_NAME"; }
fi
if [ -z "$VERSION_CODE" ]; then
  VERSION_CODE="$(conf VERSION_CODE)"
  [ -n "$VERSION_CODE" ] || VERSION_CODE="$(git rev-list --count HEAD 2>/dev/null)"
  [ -n "$VERSION_CODE" ] || { VERSION_CODE=1; echo "build-apk.sh: no git history: version code 1"; }
fi
APK_NAME="${APK_NAME:-$(conf APK_NAME)}"; APK_NAME="${APK_NAME:-F18droid-${VERSION_CODE}.apk}"
[ -n "$APPLICATION_ID" ] && [ -n "$APP_NAME" ] && [ -n "$APP_ICON" ] || { echo "build-apk.sh: incomplete $CONF" >&2; exit 1; }
rm -rf "$O" && mkdir -p "$O/classes" "$O/dex" "$O/gen" "$O/res-src"
cp -R app/res/. "$O/res-src/"
subst() { sed -e "s|\${APPLICATION_ID}|$APPLICATION_ID|g" -e "s|\${APP_NAME}|$APP_NAME|g" -e "s|\${APP_ICON}|$APP_ICON|g" "$1" > "$2"; }
subst app/AndroidManifest.xml "$O/AndroidManifest.xml"
subst app/res/xml/shortcuts.xml "$O/res-src/xml/shortcuts.xml"
subst app/res/xml/shortcuts_classic.xml "$O/res-src/xml/shortcuts_classic.xml"
"$BT/aapt2" compile --dir "$O/res-src" -o "$O/res.zip"
"$BT/aapt2" link --debug-mode -o "$O/base.apk" -I "$JAR" --manifest "$O/AndroidManifest.xml" --java "$O/gen" \
  --rename-manifest-package "$APPLICATION_ID" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$O/res.zip"
# The production kernel trust anchor is generated from the verified kernel artifact into the
# build directory (the tracked copy stays fail-closed). Experimental host classes are part of
# the app's compile source set, as in every preview build since R117.
# The generator refuses to write inside the source tree (tracked template stays fail-closed),
# so generate into a temporary directory outside the repository and clean it up on exit.
GEN_OUT="$(mktemp -d "${TMPDIR:-/tmp}/f18droid-gen.XXXXXX")"
trap 'rm -rf "$GEN_OUT"' EXIT
GEN_ABH="$GEN_OUT/dev/idroid/panel/ApprovedBuildHashes.java"
mkdir -p "$(dirname "$GEN_ABH")"
python3 scripts/generate-approved-build-hashes.py --kernel build/android/ikernel \
  --manifest build/kernel-android/kernel-build-config.json --output "$GEN_ABH"
JAVA_SOURCES=$(find app/src experimental/host/java "$O/gen" "$GEN_OUT" -name '*.java' \
  ! -path 'experimental/host/java/dev/idroid/panel/ApprovedBuildHashes.java')
javac --release 8 -Xlint:-options -cp "$JAR" -d "$O/classes" $JAVA_SOURCES
"$BT/d8" --lib "$JAR" --min-api 26 --output "$O/dex" $(find "$O/classes" -name '*.class')
(cd "$O/dex" && zip -q -j ../base.apk classes.dex)
mkdir -p "$O/lib/arm64-v8a"
cp build/android/ikernel "$O/lib/arm64-v8a/libikernel.so"
# The display link's two native pieces: the app's library and the relay a host of another user
# runs as the app's (tools/display-relay.c), a program named as a library so that it is unpacked.
NDK="${ANDROID_NDK:-$SDK/ndk/29.0.14206865}"
CC="$NDK/toolchains/llvm/prebuilt/$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)/bin/aarch64-linux-android29-clang"
"$CC" -O2 -Wall -Wextra -shared -fPIC -o "$O/lib/arm64-v8a/libidroidpanel.so" app/jni/display.c app/jni/video.c \
  -landroid -lnativewindow -llog -ldl
"$CC" -O2 -Wall -Wextra -fPIE -pie -o "$O/lib/arm64-v8a/libidroidrelay.so" tools/display-relay.c
(cd "$O" && zip -q base.apk lib/arm64-v8a/libikernel.so lib/arm64-v8a/libidroidpanel.so lib/arm64-v8a/libidroidrelay.so)
# Hardware rendering, where it is built (scripts/build-gpu.sh; gpu/README.md): the GPU's
# host, its library and the library's compile helper, programs named as libraries like
# ikernel, without their debug information; and iOS's side, the Metal bundle, as assets
# the app puts into the root (app/src/.../Gpu.java).
if [ -f build/gpu/host/bin/gpu-host ] && [ -d build/gpu/bundle/reims-graphics.bundle ]; then
  STRIP="$(dirname "$CC")/llvm-strip"
  "$STRIP" -o "$O/lib/arm64-v8a/libgpuhost.so" build/gpu/host/bin/gpu-host
  "$STRIP" -o "$O/lib/arm64-v8a/libreims_vgpu.so" build/gpu/host/lib/libreims_vgpu.so
  "$STRIP" -o "$O/lib/arm64-v8a/libreims_vgpu_compile.so" build/gpu/host/bin/reims-vgpu-compile
  mkdir -p "$O/assets/gpu"
  cp -R build/gpu/bundle/reims-graphics.bundle "$O/assets/gpu/"
  (cd "$O" && zip -q -r base.apk lib/arm64-v8a/libgpuhost.so lib/arm64-v8a/libreims_vgpu.so \
    lib/arm64-v8a/libreims_vgpu_compile.so assets/gpu)
  # The Vulkan adapter works with the system driver even in builds without Mesa; Turnip / PanVK
  # (scripts/build-gpu.sh driver) live in the same directory, with their licenses.
  if [ -f build/gpu/driver/libidroid_vulkan.so ]; then
    cp build/gpu/driver/*.so "$O/lib/arm64-v8a/"
    DRIVER_LIBS="$(cd build/gpu/driver && ls *.so | sed 's|^|lib/arm64-v8a/|')"
    (cd "$O" && zip -q base.apk $DRIVER_LIBS)
  else
    echo "build-apk.sh: no build/gpu/driver: no Vulkan adapter or bundled Mesa driver"
  fi
else
  echo "build-apk.sh: no build/gpu: the app will draw on the CPU"
fi
# The firmware's preparation on the device (tools/fwprep, Go with cgo for LZFSE): what the
# app's first-run guide runs after the download (app/src/.../FirmwareInstall.java).
if command -v go >/dev/null; then
  scripts/build-fwprep.sh android
  cp build/android/fwprep "$O/lib/arm64-v8a/libfwprep.so"
  (cd "$O" && zip -q base.apk lib/arm64-v8a/libfwprep.so)
  # The licenses of what it links, Go's and the modules' (the module cache writes a capital
  # as "!" and the small letter), for the settings' license page (SettingsActivity).
  MODS="$(go env GOMODCACHE)"
  mkdir -p "$O/assets"
  {
    echo "== Go $(go env GOVERSION)"
    go_lic=""
    for cand in "$(go env GOROOT)/LICENSE" /usr/share/licenses/golang/LICENSE /usr/share/doc/golang/copyright; do
      if [ -f "$cand" ]; then go_lic="$cand"; break; fi
    done
    if [ -n "$go_lic" ]; then cat "$go_lic"; else echo "(Go BSD-3-Clause license: https://go.dev/LICENSE)"; fi
    echo
    go version -m build/android/fwprep | awk '$1 == "dep" { print $2, $3 }' | while read -r mod ver; do
      dir="$MODS/$(echo "$mod" | sed 's/[A-Z]/!&/g' | tr 'A-Z' 'a-z')@$ver"
      lic="$(ls "$dir"/LICENSE* "$dir"/LICENCE* "$dir"/COPYING* "$dir"/UNLICENSE* 2>/dev/null | head -1)"
      echo "== $mod $ver"
      if [ -n "$lic" ]; then cat "$lic"; else echo "(no license file: https://pkg.go.dev/$mod@$ver)"; fi
      echo
    done
  } > "$O/assets/NOTICES.txt"
  (cd "$O" && zip -q base.apk assets/NOTICES.txt)
else
  echo "build-apk.sh: no Go: the app cannot prepare a downloaded firmware"
fi
# Both the standalone shim and a full driver build carry license notices.
if [ -f "$O/lib/arm64-v8a/libidroid_vulkan.so" ]; then
  mkdir -p "$O/assets"
  cat build/gpu/driver/LICENSES.txt >> "$O/assets/NOTICES.txt"
  (cd "$O" && zip -q base.apk assets/NOTICES.txt)
fi
if [ -f build/camera/H13ISP.mediacapture ]; then
  mkdir -p "$O/assets/camera"
  cp build/camera/H13ISP.mediacapture "$O/assets/camera/"
  (cd "$O" && zip -q base.apk assets/camera/H13ISP.mediacapture)
else
  echo "build-apk.sh: no build/camera/H13ISP.mediacapture: guest camera unavailable"
fi
# The speaker's driver (scripts/build-audio.sh), which the app puts into the root at every boot
# (app/src/.../GuestFiles.java).
if [ -f build/guest-audio/iDroidAudio.driver/iDroidAudio ]; then
  mkdir -p "$O/assets/audio"
  cp -R build/guest-audio/iDroidAudio.driver "$O/assets/audio/"
  (cd "$O" && zip -q -r base.apk assets/audio)
else
  echo "build-apk.sh: no build/guest-audio: iOS will have no sound device"
fi
# GuestFiles installs the bundled daemons in /usr/libexec and registers their jobs.
mkdir -p "$O/assets/daemons"
for daemon in build/guest-installer/idroid-installd build/guest-dns/idroid-dns build/guest-photoimportd/idroid-photoimportd build/camera/idroid-camera-zoom.dylib build/camera/idroid-h13isp.dylib build/camera/idroid-status-bar.dylib build/camera/idroid-keyboard-layout.dylib build/camera/idroid-heif-shim.dylib; do
  if [ -f "$daemon" ]; then
    cp "$daemon" "$O/assets/daemons/"
  else
    echo "build-apk.sh: no $daemon"
  fi
done
(cd "$O" && zip -q -r base.apk assets/daemons)
# VideoToolbox system encoder plug-in, installed by GuestFiles into System/Library/VideoEncoders.
if [ -f build/camera/H264H7.videoencoder ]; then
  mkdir -p "$O/assets/airplay"
  cp build/camera/H264H7.videoencoder "$O/assets/airplay/"
  [ ! -f build/camera/libidroid_heif.dylib ] || cp build/camera/libidroid_heif.dylib "$O/assets/airplay/"
  (cd "$O" && zip -q -r base.apk assets/airplay)
else
  echo "build-apk.sh: no build/camera/H264H7.videoencoder: generic video encoding unavailable"
fi

if [ -d build/guest-installer/share ]; then
  mkdir -p "$O/assets/share"
  cp -R build/guest-installer/share/Payload "$O/assets/share/"
  (cd "$O" && zip -q -r base.apk assets/share)
fi
# The app's own license, for the settings' license page.
mkdir -p "$O/assets" && cp LICENSE "$O/assets/LICENSE"
(cd "$O" && zip -q base.apk assets/LICENSE)
# Refuse to package a kernel whose actual build flags, binary hash, source
# commit, or APK payload do not match the verified kernel build manifest.
GPU_SRC="${IDROID_GPU_SRC:-work/src}"
python3 scripts/verify-kernel-build.py --build-dir build/kernel-android --source . \
  --manifest build/kernel-android/kernel-build-config.json \
  --installed-kernel build/android/ikernel --gpu-src "$GPU_SRC" \
  --android-ndk "$NDK" --apk "$O/base.apk" --require-clean
"$BT/zipalign" -f 4 "$O/base.apk" "$O/aligned.apk"
# Independent signing configuration from app/standalone.properties (never the upstream debug key).
KS="${SIGNING_STORE:-$(conf SIGNING_STORE)}"; KA="${SIGNING_ALIAS:-$(conf SIGNING_ALIAS)}"; KP="${SIGNING_STORE_PASS:-$(conf SIGNING_STORE_PASS)}"; KKP="${SIGNING_KEY_PASS:-$(conf SIGNING_KEY_PASS)}"
[ -n "$KS" ] && [ -n "$KA" ] || { echo "build-apk.sh: signing config missing in $CONF" >&2; exit 1; }
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass "$KP" -keypass "$KKP" -alias "$KA" -keyalg RSA \
  -keysize 2048 -validity 10000 -dname "CN=F18droid Research" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KP" --key-pass "pass:$KKP" --out "$O/$APK_NAME" "$O/aligned.apk"
cp "$O/$APK_NAME" "$O/idroid.apk"
ls -l "$O/$APK_NAME" "$O/idroid.apk"
echo "build-apk.sh: version $VERSION_NAME ($VERSION_CODE)"
