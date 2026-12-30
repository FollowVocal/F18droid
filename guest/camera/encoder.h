// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#import <Foundation/Foundation.h>
#include <MacTypes.h>

// Registers the Android codec with this process's VideoToolbox as its hardware encoder of
// `codec`: kCMVideoCodecType_H264 for the camera's recordings, kCMVideoCodecType_HEVC for the
// screen sent to an AirPlay receiver (guest/airplay). `identifier` is the encoder's ID for a
// client that asks for one by name, or nil.
void registerVideoEncoder(OSType codec, NSString *identifier);

// Same backend, but exposes the VideoToolbox property interface for every codec so generic
// clients (AVAssetWriter, VideoToolbox, ImageIO) can configure an H.264/HEVC session.
void registerGenericVideoEncoder(OSType codec, NSString *identifier);
