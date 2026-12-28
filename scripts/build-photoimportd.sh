#!/bin/sh
# Builds idroid-photoimportd, the guest Photos importer for host-encoded HEIC.
set -eu
O=build/guest-photoimportd
mkdir -p "$O"
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=18.0 -O2 -fobjc-arc \
  -framework Foundation -framework Photos -framework UniformTypeIdentifiers \
  -framework AVFoundation -framework CoreMedia -framework CoreVideo -framework ImageIO -framework CoreGraphics \
  guest/photoimportd/idroid-photoimportd.m -o "$O/idroid-photoimportd"
rm -rf "$O/idroid-photoimportd.dSYM"
codesign -f -s - --entitlements guest/photoimportd/idroid-photoimportd.entitlements "$O/idroid-photoimportd" 2>/dev/null
ls -l "$O/idroid-photoimportd"
