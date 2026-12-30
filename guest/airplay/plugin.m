// SPDX-License-Identifier: GPL-3.0-or-later

// Hardware video encoders hosted in VideoToolbox's plug-in slot H264H7.videoencoder, which the
// phone's firmware does not carry. Every process that looks for encoders loads this plug-in and
// calls H264H7EncoderRegister(). Reuses guest/camera/encoder.m and the Android app's MediaCodec
// through /dev/idroid-camera-encoder (AVC, mode 8) and /dev/idroid-screen-encoder (HEVC, mode 9).
// cameracaptured already registers its own AVC encoder in provider.m; only HEVC is added there.
#include <CoreMedia/CoreMedia.h>
#include <stdlib.h>
#include <string.h>

#include "../camera/encoder.h"

__attribute__((visibility("default"))) void H264H7EncoderRegister(void) {
  const char *prog = getprogname();
  if (!strcmp(prog ? prog : "", "cameracaptured")) {
    registerGenericVideoEncoder(kCMVideoCodecType_HEVC, @"com.apple.videotoolbox.videoencoder.hevc");
    return;
  }
  registerGenericVideoEncoder(kCMVideoCodecType_H264, nil);
  registerGenericVideoEncoder(kCMVideoCodecType_HEVC, @"com.apple.videotoolbox.videoencoder.hevc");
}
