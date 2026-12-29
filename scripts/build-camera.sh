#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
set -eu
cd "$(dirname "$0")/.."
out=build/camera/H13ISP.mediacapture
mkdir -p build/camera
# cameracaptured loads Core Media, CMCapture and CMCaptureDevice before the ISP factory.
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -O2 \
    -dynamiclib -Wl,-not_for_dyld_shared_cache -fno-objc-arc -fno-objc-msgsend-selector-stubs -framework Foundation -framework CoreMedia -framework CoreVideo \
    -framework Accelerate -framework CoreFoundation -framework VideoToolbox -Wl,-U,_BWCMSampleBufferCreateCopyWithNewPixelBuffer \
    -Wl,-U,_CMBaseObjectGetDerivedStorage,-U,_CMDerivedObjectCreate \
    -Wl,-U,_FigCaptureDeviceGetClassID,-U,_FigCaptureStreamGetClassID \
    -Wl,-install_name,/System/Library/MediaCapture/H13ISP.mediacapture \
    guest/camera/provider.m guest/camera/preview-layer.m guest/camera/encoder.m -o "$out"
codesign -fs - "$out"

zoom=build/camera/idroid-camera-zoom.dylib
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -O2 \
    -dynamiclib -fno-objc-msgsend-selector-stubs -framework Foundation \
    -install_name /usr/libexec/idroid-camera-zoom.dylib guest/camera/CameraZoom.m -o "$zoom"
codesign -fs - "$zoom"

# Panel hooks for SpringBoard: status bar / Dynamic Island aligned to the Android camera
# hole (upstream 6e6ef80) and the Home Screen/App Library layout for non-iPhone widths.
sbar=build/camera/idroid-status-bar.dylib
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -Os -Wall \
    -dynamiclib -Wl,-not_for_dyld_shared_cache -fno-objc-msgsend-selector-stubs \
    -framework Foundation -framework UIKit \
    -install_name /usr/libexec/idroid-status-bar.dylib \
    guest/panel/StatusBar.m guest/panel/HomeLayout.m guest/panel/IconEditing.m -o "$sbar"
codesign -fs - "$sbar"
# The iOS 18 keyboard compatibility container used by phone apps.
keyboard=build/camera/idroid-keyboard-layout.dylib
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -Os -Wall -Wextra -Werror \
    -fobjc-arc -fblocks -dynamiclib -Wl,-not_for_dyld_shared_cache -fno-objc-msgsend-selector-stubs \
    -framework Foundation -framework CoreGraphics \
    -install_name /usr/libexec/idroid-keyboard-layout.dylib guest/panel/KeyboardLayout.m -o "$keyboard"
codesign -fs - "$keyboard"

# The preload copy packaged as assets/daemons/idroid-h13isp.dylib is the same provider.
cp "$out" build/camera/idroid-h13isp.dylib

# VideoToolbox system encoder plug-in (H264H7.videoencoder), so AVAssetWriter/VideoToolbox and
# ImageIO in any Guest process can use the Android MediaCodec backend. cameracaptured already
# registers AVC inside provider.m; this plug-in adds generic AVC and HEVC to the encoder list.
venc=build/camera/H264H7.videoencoder
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -O2 -Wall \
    -fvisibility=hidden -dynamiclib -Wl,-not_for_dyld_shared_cache -fno-objc-arc -fno-objc-msgsend-selector-stubs \
    -framework Foundation -framework CoreMedia -framework CoreVideo \
    -framework Accelerate -framework CoreFoundation -framework VideoToolbox \
    -Wl,-U,_CMBaseObjectGetDerivedStorage,-U,_CMDerivedObjectCreate \
    -Wl,-install_name,/System/Library/VideoEncoders/H264H7.videoencoder \
    guest/airplay/plugin.m guest/camera/encoder.m -o "$venc"
codesign -fs - "$venc"

heif=build/camera/libidroid_heif.dylib
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -O2 -Wall \
    -dynamiclib -Wl,-not_for_dyld_shared_cache -fobjc-arc -fvisibility=hidden \
    -framework Foundation -framework CoreFoundation -framework CoreGraphics \
    -framework CoreVideo -framework VideoToolbox \
    -install_name /System/Library/VideoEncoders/libidroid_heif.dylib \
    guest/camera/heif_bridge.m -o "$heif"
codesign -fs - "$heif"

shim=build/camera/idroid-heif-shim.dylib
xcrun --sdk iphoneos clang -arch arm64e -miphoneos-version-min=16.0 -O2 -Wall \
    -dynamiclib -Wl,-not_for_dyld_shared_cache -fobjc-arc -fvisibility=hidden \
    -framework Foundation -framework CoreFoundation -framework CoreGraphics \
    -framework CoreVideo -framework VideoToolbox -framework ImageIO \
    -install_name /usr/libexec/idroid-heif-shim.dylib \
    guest/camera/heif_shim.m guest/camera/heif_bridge.m -o "$shim"
codesign -fs - "$shim"
