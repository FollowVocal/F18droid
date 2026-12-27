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
# The preload copy packaged as assets/daemons/idroid-h13isp.dylib is the same provider.
cp "$out" build/camera/idroid-h13isp.dylib
