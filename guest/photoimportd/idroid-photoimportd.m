// SPDX-License-Identifier: GPL-3.0-or-later

// idroid-photoimportd: imports stills and Live Photo compatibility pairs produced on the Android
// host into the guest Photos library through PHPhotoLibrary's public asset-creation API.
//
// Files are taken from /private/var/mobile/Media/iDroidPhotoInbox/:
//   *.heic / *.jpg  -> PHAssetCreationRequest + PHAssetResourceTypePhoto
//   Live_*.raw + matching Live_*.jpg -> encode raw NV12 camera preview frames to a QuickTime MOV
//       (AVAssetWriter, H.264 guest plugin), re-wrap the still JPEG with a shared MakerApple 17 /
//       QuickTime content identifier and add Photo + PairedVideo resources as one Live Photo.
// Files are atomically renamed into done/ after Photos accepted them, and every outcome is
// appended to status.log so the host can verify the import.

#import <Foundation/Foundation.h>
#import "../camera/LiveShot.h"
#include <unistd.h>
#include <stdatomic.h>
#import <Photos/Photos.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#import <AVFoundation/AVFoundation.h>
#import <CoreMedia/CoreMedia.h>
#include <CoreMedia/CMFormatDescription.h>
#import <CoreVideo/CoreVideo.h>
#import <ImageIO/ImageIO.h>
#import <CoreGraphics/CoreGraphics.h>
#include <AudioToolbox/AudioToolbox.h>

static NSString *const kInbox = @"/private/var/mobile/Media/iDroidPhotoInbox";

static void appendStatus(NSString *line) {
  NSString *path = [kInbox stringByAppendingPathComponent:@"status.log"];
  NSFileManager *fm = [NSFileManager defaultManager];
  if (![fm fileExistsAtPath:path]) [fm createFileAtPath:path contents:nil attributes:nil];
  NSFileHandle *fh = [NSFileHandle fileHandleForWritingAtPath:path];
  if (!fh) return;
  @try {
    [fh seekToEndOfFile];
    [fh writeData:[[line stringByAppendingString:@"\n"] dataUsingEncoding:NSUTF8StringEncoding]];
  } @catch (NSException *e) {
  }
  [fh closeFile];
}

static NSString *timestamp(void) {
  NSDateFormatter *f = [NSDateFormatter new];
  f.dateFormat = @"yyyy-MM-dd HH:mm:ss.SSS";
  return [f stringFromDate:[NSDate date]];
}

static void ensureAuthorized(void (^done)(BOOL)) {
  PHAccessLevel level = PHAccessLevelAddOnly;
  PHAuthorizationStatus st = [PHPhotoLibrary authorizationStatusForAccessLevel:level];
  if (st == PHAuthorizationStatusAuthorized || st == PHAuthorizationStatusLimited) {
    appendStatus([NSString stringWithFormat:@"%@ auth status=%ld (ready)", timestamp(), (long)st]);
    done(YES);
    return;
  }
  appendStatus([NSString stringWithFormat:@"%@ auth status=%ld requesting", timestamp(), (long)st]);
  [PHPhotoLibrary requestAuthorizationForAccessLevel:level handler:^(PHAuthorizationStatus newStatus) {
    appendStatus([NSString stringWithFormat:@"%@ auth request result=%ld", timestamp(), (long)newStatus]);
    done(newStatus == PHAuthorizationStatusAuthorized || newStatus == PHAuthorizationStatusLimited);
  }];
}

static uint32_t rd32(const uint8_t *p) {
  return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static BOOL waitUntil(BOOL (^cond)(void), double seconds) {
  NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:seconds];
  while (!cond()) {
    if ([deadline timeIntervalSinceNow] <= 0) return NO;
    [NSThread sleepForTimeInterval:0.01];
  }
  return YES;
}

static BOOL appendLivePcm(AVAssetWriterInput *audioIn, NSData *pcm) {
  if (!audioIn || pcm.length < 2) return NO;
  AudioStreamBasicDescription asbd = {0};
  asbd.mSampleRate = 48000;
  asbd.mFormatID = kAudioFormatLinearPCM;
  asbd.mFormatFlags = kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked;
  asbd.mBytesPerPacket = 2;
  asbd.mFramesPerPacket = 1;
  asbd.mBytesPerFrame = 2;
  asbd.mChannelsPerFrame = 1;
  asbd.mBitsPerChannel = 16;
  CMAudioFormatDescriptionRef afd = NULL;
  if (CMAudioFormatDescriptionCreate(kCFAllocatorDefault, &asbd, 0, NULL, 0, NULL, NULL, &afd) != noErr || !afd)
    return NO;
  const uint8_t *bytes = pcm.bytes;
  NSUInteger totalFrames = pcm.length / 2;
  NSUInteger frame = 0;
  BOOL ok = YES;
  while (frame < totalFrames) {
    if (!waitUntil(^BOOL{ return audioIn.readyForMoreMediaData; }, 3.0)) { ok = NO; break; }
    NSUInteger chunk = totalFrames - frame;
    if (chunk > 4800) chunk = 4800;
    size_t byteCount = chunk * 2;
    CMBlockBufferRef bb = NULL;
    if (CMBlockBufferCreateWithMemoryBlock(kCFAllocatorDefault, NULL, byteCount, kCFAllocatorDefault,
                                           NULL, 0, byteCount, kCMBlockBufferAssureMemoryNowFlag, &bb) != noErr || !bb) {
      ok = NO; break;
    }
    CMBlockBufferReplaceDataBytes(bytes + frame * 2, bb, 0, byteCount);
    CMSampleTimingInfo timing = {CMTimeMake(1, 48000), CMTimeMake((int64_t)frame, 48000), kCMTimeInvalid};
    CMSampleBufferRef sb = NULL;
    OSStatus st = CMSampleBufferCreateReady(kCFAllocatorDefault, bb, afd, (CMItemCount)chunk, 1,
                                            &timing, 0, NULL, &sb);
    CFRelease(bb);
    if (st != noErr || !sb) { ok = NO; break; }
    BOOL appended = [audioIn appendSampleBuffer:sb];
    CFRelease(sb);
    if (!appended) { ok = NO; break; }
    frame += chunk;
  }
  CFRelease(afd);
  return ok;
}

static CMAudioFormatDescriptionRef makeLivePcmFormat(void) {
  AudioStreamBasicDescription asbd = {0};
  asbd.mSampleRate = 48000;
  asbd.mFormatID = kAudioFormatLinearPCM;
  asbd.mFormatFlags = kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked;
  asbd.mBytesPerPacket = 2;
  asbd.mFramesPerPacket = 1;
  asbd.mBytesPerFrame = 2;
  asbd.mChannelsPerFrame = 1;
  asbd.mBitsPerChannel = 16;
  CMAudioFormatDescriptionRef afd = NULL;
  if (CMAudioFormatDescriptionCreate(kCFAllocatorDefault, &asbd, 0, NULL, 0, NULL, NULL, &afd) != noErr)
    return NULL;
  return afd;
}

// Append ONE 100 ms PCM chunk. The caller interleaves chunks with video frames so the
// AVAssetWriter interleaving window never stalls (the old append-all-video-then-audio
// order stopped after ~1.3 s when the writer waited for the missing audio track).
static BOOL appendLivePcmChunk(AVAssetWriterInput *audioIn, CMAudioFormatDescriptionRef afd,
                               NSData *pcm, NSUInteger frame, NSUInteger totalFrames) {
  if (!audioIn || !afd || pcm.length < 2 || frame >= totalFrames) return YES;
  if (!waitUntil(^BOOL{ return audioIn.readyForMoreMediaData; }, 5.0)) return NO;
  NSUInteger chunk = totalFrames - frame;
  if (chunk > 4800) chunk = 4800;
  size_t byteCount = chunk * 2;
  CMBlockBufferRef bb = NULL;
  if (CMBlockBufferCreateWithMemoryBlock(kCFAllocatorDefault, NULL, byteCount, kCFAllocatorDefault,
                                         NULL, 0, byteCount, kCMBlockBufferAssureMemoryNowFlag, &bb) != noErr || !bb)
    return NO;
  CMBlockBufferReplaceDataBytes((const uint8_t *)pcm.bytes + frame * 2, bb, 0, byteCount);
  CMSampleTimingInfo timing = {CMTimeMake(1, 48000), CMTimeMake((int64_t)frame, 48000), kCMTimeInvalid};
  CMSampleBufferRef sb = NULL;
  OSStatus st = CMSampleBufferCreateReady(kCFAllocatorDefault, bb, afd, (CMItemCount)chunk, 1,
                                          &timing, 0, NULL, &sb);
  CFRelease(bb);
  if (st != noErr || !sb) return NO;
  BOOL appended = [audioIn appendSampleBuffer:sb];
  CFRelease(sb);
  return appended;
}

static CGAffineTransform liveVideoTransformForOrientation(int orientation) {
  switch (orientation) {
    case 2: return CGAffineTransformMakeScale(-1, 1);
    case 3: return CGAffineTransformMakeRotation(M_PI);
    case 4: return CGAffineTransformMakeScale(1, -1);
    case 5: return CGAffineTransformConcat(CGAffineTransformMakeScale(-1, 1),
                                           CGAffineTransformMakeRotation(-M_PI_2));
    case 6: return CGAffineTransformMakeRotation(M_PI_2);
    case 7: return CGAffineTransformConcat(CGAffineTransformMakeScale(-1, 1),
                                           CGAffineTransformMakeRotation(M_PI_2));
    case 8: return CGAffineTransformMakeRotation(-M_PI_2);
    default: return CGAffineTransformIdentity;
  }
}

static NSString *writeLiveMovie(NSData *raw, NSString *dir, int w, int h, int fps, int count,
                                int pre, NSData *pcm, NSString *uuid, int orientation,
                                NSString *make, NSString *model, NSString *software) {
  const uint8_t *bytes = raw.bytes;
  NSUInteger frameBytes = (NSUInteger)w * h * 3 / 2;
  if (raw.length < 24 + frameBytes * (NSUInteger)count) return nil;
  NSString *path = [dir stringByAppendingPathComponent:
      [NSString stringWithFormat:@".live-%@.mov", [[NSUUID UUID] UUIDString]]];
  NSError *e = nil;
  AVAssetWriter *writer = [AVAssetWriter assetWriterWithURL:[NSURL fileURLWithPath:path]
                                                   fileType:AVFileTypeQuickTimeMovie error:&e];
  if (!writer) return nil;
  NSDictionary *vs = @{AVVideoCodecKey: AVVideoCodecTypeH264,
                       AVVideoWidthKey: @(w), AVVideoHeightKey: @(h),
                       AVVideoCompressionPropertiesKey: @{AVVideoAverageBitRateKey: @1500000}};
  AVAssetWriterInput *in = [AVAssetWriterInput assetWriterInputWithMediaType:AVMediaTypeVideo
                                                              outputSettings:vs];
  in.expectsMediaDataInRealTime = NO;
  // Match the paired still JPEG's display orientation (never assume back-camera 6).
  in.transform = liveVideoTransformForOrientation(orientation);
  NSDictionary *pba = @{(id)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_32BGRA),
                        (id)kCVPixelBufferWidthKey: @(w), (id)kCVPixelBufferHeightKey: @(h)};
  AVAssetWriterInputPixelBufferAdaptor *ad =
      [AVAssetWriterInputPixelBufferAdaptor assetWriterInputPixelBufferAdaptorWithAssetWriterInput:in
          sourcePixelBufferAttributes:pba];
  if (![writer canAddInput:in]) return nil;
  [writer addInput:in];
  CMFormatDescriptionRef metaFD = NULL;
  NSDictionary *metaSpec = @{
    (id)kCMMetadataFormatDescriptionMetadataSpecificationKey_Identifier :
        @"mdta/com.apple.quicktime.still-image-time",
    (id)kCMMetadataFormatDescriptionMetadataSpecificationKey_DataType :
        @"com.apple.metadata.datatype.int8"
  };
  OSStatus metaStatus = CMMetadataFormatDescriptionCreateWithMetadataSpecifications(
      kCFAllocatorDefault, kCMMetadataFormatType_Boxed,
      (__bridge CFArrayRef)@[ metaSpec ], &metaFD);
  AVAssetWriterInput *metaIn = nil;
  AVAssetWriterInputMetadataAdaptor *metaAd = nil;
  if (metaStatus == noErr && metaFD) {
    metaIn = [AVAssetWriterInput assetWriterInputWithMediaType:AVMediaTypeMetadata
                                               outputSettings:nil
                                           sourceFormatHint:metaFD];
    metaIn.expectsMediaDataInRealTime = NO;
    if ([writer canAddInput:metaIn]) {
      [writer addInput:metaIn];
      metaAd = [AVAssetWriterInputMetadataAdaptor
          assetWriterInputMetadataAdaptorWithAssetWriterInput:metaIn];
    } else {
      metaIn = nil;
    }
    CFRelease(metaFD);
  }
  AVAssetWriterInput *audioIn = nil;
  if (pcm.length >= 2) {
    NSDictionary *audioSettings = @{
      AVFormatIDKey : @(kAudioFormatMPEG4AAC),
      AVSampleRateKey : @48000,
      AVNumberOfChannelsKey : @1,
      AVEncoderBitRateKey : @64000
    };
    audioIn = [AVAssetWriterInput assetWriterInputWithMediaType:AVMediaTypeAudio
                                                outputSettings:audioSettings];
    audioIn.expectsMediaDataInRealTime = NO;
    if ([writer canAddInput:audioIn]) [writer addInput:audioIn];
    else audioIn = nil;
  }
  NSMutableArray *movieMeta = [NSMutableArray array];
  AVMutableMetadataItem *cid = [AVMutableMetadataItem metadataItem];
  cid.identifier = AVMetadataIdentifierQuickTimeMetadataContentIdentifier;
  cid.value = uuid;
  [movieMeta addObject:cid];
  if (make.length) {
    AVMutableMetadataItem *m = [AVMutableMetadataItem metadataItem];
    m.identifier = AVMetadataIdentifierQuickTimeMetadataMake;
    m.value = make;
    [movieMeta addObject:m];
  }
  if (model.length) {
    AVMutableMetadataItem *m = [AVMutableMetadataItem metadataItem];
    m.identifier = AVMetadataIdentifierQuickTimeMetadataModel;
    m.value = model;
    [movieMeta addObject:m];
  }
  if (software.length) {
    AVMutableMetadataItem *m = [AVMutableMetadataItem metadataItem];
    m.identifier = AVMetadataIdentifierQuickTimeMetadataSoftware;
    m.value = software;
    [movieMeta addObject:m];
  }
  writer.metadata = movieMeta;
  if (![writer startWriting]) { [[NSFileManager defaultManager] removeItemAtPath:path error:nil]; return nil; }
  [writer startSessionAtSourceTime:kCMTimeZero];
  int appended = 0;
  const char *why = "ok";
  CMAudioFormatDescriptionRef pcmFmt = audioIn ? makeLivePcmFormat() : NULL;
  NSUInteger totalAudio = pcm.length / 2;
  NSUInteger audioFrame = 0;
  BOOL audioOk = audioIn != NULL;
  BOOL metaOk = NO;
  BOOL metaTried = NO;
  // Write all audio before video and finish the audio input: the Guest AVAssetWriter stalls
  // video input readyForMoreMediaData after ~1.3 s when audio is interleaved/scheduled later.
  while (audioIn && pcmFmt && audioOk && audioFrame < totalAudio) {
    if (!appendLivePcmChunk(audioIn, pcmFmt, pcm, audioFrame, totalAudio)) { audioOk = NO; break; }
    audioFrame += MIN((NSUInteger)4800, totalAudio - audioFrame);
  }
  if (audioIn && audioFrame == 0 && totalAudio > 0) audioOk = NO;
  if (audioIn && audioOk) [audioIn markAsFinished];
  for (int i = 0; i < count; i++) {
    if (!waitUntil(^BOOL{ return in.readyForMoreMediaData; }, 5.0)) { why = "input_not_ready"; break; }
    CVPixelBufferRef pb = NULL;
    CVReturn cvr = CVPixelBufferPoolCreatePixelBuffer(NULL, ad.pixelBufferPool, &pb);
    if (cvr != kCVReturnSuccess || !pb) { why = "pixel_buffer_pool"; break; }
    CVPixelBufferLockBaseAddress(pb, 0);
    uint8_t *dst = (uint8_t *)CVPixelBufferGetBaseAddress(pb);
    size_t stride = CVPixelBufferGetBytesPerRow(pb);
    const uint8_t *frame = bytes + 28 + (NSUInteger)i * frameBytes;
    const uint8_t *yplane = frame;
    const uint8_t *uv = frame + w * h;
    for (int y = 0; y < h; y++) {
      uint8_t *row = dst + (size_t)y * stride;
      for (int x = 0; x < w; x++) {
        int Y = yplane[y * w + x];
        int U = uv[(y / 2) * w + (x / 2) * 2] - 128;
        int V = uv[(y / 2) * w + (x / 2) * 2 + 1] - 128;
        int c = Y - 16;
        int r = (298 * c + 409 * V + 128) >> 8;
        int g = (298 * c - 100 * U - 208 * V + 128) >> 8;
        int b = (298 * c + 516 * U + 128) >> 8;
        row[x * 4 + 0] = (uint8_t)(b < 0 ? 0 : b > 255 ? 255 : b);
        row[x * 4 + 1] = (uint8_t)(g < 0 ? 0 : g > 255 ? 255 : g);
        row[x * 4 + 2] = (uint8_t)(r < 0 ? 0 : r > 255 ? 255 : r);
        row[x * 4 + 3] = 255;
      }
    }
    CVPixelBufferUnlockBaseAddress(pb, 0);
    if (![ad appendPixelBuffer:pb withPresentationTime:CMTimeMake(i, fps)]) {
      CVPixelBufferRelease(pb);
      why = "append_failed";
      break;
    }
    CVPixelBufferRelease(pb);
    appended++;
    if (metaAd && metaIn && !metaTried && pre >= 0 && pre < count && i == 0) {
      metaTried = YES;
      AVMutableMetadataItem *ti = [AVMutableMetadataItem metadataItem];
      ti.identifier = @"mdta/com.apple.quicktime.still-image-time";
      ti.dataType = @"com.apple.metadata.datatype.int8";
      ti.value = [NSNumber numberWithChar:0];
      AVMutableTimedMetadataGroup *group = [[AVMutableTimedMetadataGroup alloc]
          initWithItems:@[ ti ]
              timeRange:CMTimeRangeMake(CMTimeMake(pre, fps), CMTimeMake(1, fps))];
      if (group && waitUntil(^BOOL{ return metaIn.readyForMoreMediaData; }, 5.0) &&
          [metaAd appendTimedMetadataGroup:group]) {
        metaOk = YES;
        appendStatus([NSString stringWithFormat:@"%@ live-meta ok still_frame=%d time=%.3f",
                      timestamp(), pre, (double)pre / fps]);
      } else {
        appendStatus([NSString stringWithFormat:@"%@ live-meta fail still_frame=%d", timestamp(), pre]);
      }
    }
  }
  if (pcmFmt) CFRelease(pcmFmt);
  if (metaAd && metaIn && !metaTried && pre >= 0 && pre < count) {
    AVMutableMetadataItem *ti = [AVMutableMetadataItem metadataItem];
    ti.identifier = @"mdta/com.apple.quicktime.still-image-time";
    ti.dataType = @"com.apple.metadata.datatype.int8";
    ti.value = [NSNumber numberWithChar:0];
    AVMutableTimedMetadataGroup *group = [[AVMutableTimedMetadataGroup alloc]
        initWithItems:@[ ti ]
            timeRange:CMTimeRangeMake(CMTimeMake(pre, fps), CMTimeMake(1, fps))];
    if (group && waitUntil(^BOOL{ return metaIn.readyForMoreMediaData; }, 5.0) &&
        [metaAd appendTimedMetadataGroup:group]) {
      metaOk = YES;
      appendStatus([NSString stringWithFormat:@"%@ live-meta ok still_frame=%d time=%.3f",
                    timestamp(), pre, (double)pre / fps]);
    } else {
      appendStatus([NSString stringWithFormat:@"%@ live-meta fail still_frame=%d", timestamp(), pre]);
    }
  }
  if (audioFrame < totalAudio) audioOk = NO;
  [in markAsFinished];
  if (metaIn) [metaIn markAsFinished];
  __block BOOL done = NO;
  [writer finishWritingWithCompletionHandler:^{ done = YES; }];
  waitUntil(^BOOL{ return done; }, 20.0);
  NSNumber *size = [[[NSFileManager defaultManager] attributesOfItemAtPath:path error:nil] objectForKey:NSFileSize];
  if (writer.status != AVAssetWriterStatusCompleted || size.longLongValue <= 0) {
    appendStatus([NSString stringWithFormat:@"%@ live-movie fail status=%ld err=%@ appended=%d",
                  timestamp(), (long)writer.status, writer.error.localizedDescription ?: @"-", appended]);
    [[NSFileManager defaultManager] removeItemAtPath:path error:nil];
    return nil;
  }
  appendStatus([NSString stringWithFormat:@"%@ live-movie ok frames=%d appended=%d stop=%s still_frame=%d meta=%s audio=%s pcm=%lu audio_frames=%lu/%lu bytes=%@",
                timestamp(), count, appended, why, pre, metaOk ? "yes" : "no", audioOk ? "aac" : "none",
                (unsigned long)pcm.length, (unsigned long)audioFrame, (unsigned long)totalAudio, size]);
  return path;
}

static NSString *writeLiveJpeg(NSData *jpeg, NSString *dir, NSString *uuid, int orientation,
                               NSString *make, NSString *model, NSString *software) {
  NSString *path = [dir stringByAppendingPathComponent:
      [NSString stringWithFormat:@".live-%@.jpg", [[NSUUID UUID] UUIDString]]];
  CGImageSourceRef src = CGImageSourceCreateWithData((__bridge CFDataRef)jpeg, NULL);
  if (!src) return nil;
  CGImageDestinationRef dest = CGImageDestinationCreateWithURL(
      (__bridge CFURLRef)[NSURL fileURLWithPath:path], CFSTR("public.jpeg"), 1, NULL);
  if (!dest) { CFRelease(src); return nil; }
  // Preserve the real exposure/lens metadata, override only the virtual capture identity
  // and the unified orientation selected by the Host for this shutter.
  CFDictionaryRef srcProps = CGImageSourceCopyPropertiesAtIndex(src, 0, NULL);
  NSMutableDictionary *props = srcProps ? [(__bridge NSDictionary *)srcProps mutableCopy]
                                        : [NSMutableDictionary dictionary];
  if (srcProps) CFRelease(srcProps);
  props[(id)kCGImageDestinationLossyCompressionQuality] = @0.92;
  NSMutableDictionary *tiff = [NSMutableDictionary dictionary];
  id existingTiff = props[(id)kCGImagePropertyTIFFDictionary];
  if ([existingTiff isKindOfClass:[NSDictionary class]]) [tiff addEntriesFromDictionary:existingTiff];
  if (make.length) tiff[(id)kCGImagePropertyTIFFMake] = make;
  if (model.length) tiff[(id)kCGImagePropertyTIFFModel] = model;
  if (software.length) tiff[(id)kCGImagePropertyTIFFSoftware] = software;
  props[(id)kCGImagePropertyTIFFDictionary] = tiff;
  props[(id)kCGImagePropertyOrientation] = @(orientation >= 1 && orientation <= 8 ? orientation : 1);
  // The Host JPEG carries the Android OEM lens string; keep exposure/focal tags but
  // replace vendor lens identity with the virtual Guest camera's lens name.
  NSMutableDictionary *exif = [NSMutableDictionary dictionary];
  id existingExif = props[(id)kCGImagePropertyExifDictionary];
  if ([existingExif isKindOfClass:[NSDictionary class]]) [exif addEntriesFromDictionary:existingExif];
  NSString *rawLens = [exif[(id)kCGImagePropertyExifLensModel] isKindOfClass:[NSString class]]
      ? exif[(id)kCGImagePropertyExifLensModel] : nil;
  if (rawLens.length) {
    NSString *lower = rawLens.lowercaseString;
    if ([lower containsString:@"oppo"] || [lower containsString:@"oneplus"]
        || [lower containsString:@"realme"] || [lower containsString:@"find x"]
        || [lower containsString:@"plj110"]) {
      exif[(id)kCGImagePropertyExifLensMake] = make.length ? make : @"Apple";
      exif[(id)kCGImagePropertyExifLensModel] = [NSString stringWithFormat:@"%@%@",
          model.length ? model : @"iPhone 16 Pro",
          [lower containsString:@"front"] ? @" front camera" : @" back camera"];
    }
  }
  if (exif.count) props[(id)kCGImagePropertyExifDictionary] = exif;
  NSMutableDictionary *apple = [NSMutableDictionary dictionary];
  id existingApple = props[(id)kCGImagePropertyMakerAppleDictionary];
  if ([existingApple isKindOfClass:[NSDictionary class]]) [apple addEntriesFromDictionary:existingApple];
  apple[@"17"] = uuid;
  props[(id)kCGImagePropertyMakerAppleDictionary] = apple;
  CGImageDestinationAddImageFromSource(dest, src, 0, (__bridge CFDictionaryRef)props);
  BOOL ok = CGImageDestinationFinalize(dest);
  CFRelease(dest);
  CFRelease(src);
  if (!ok) { [[NSFileManager defaultManager] removeItemAtPath:path error:nil]; return nil; }
  return path;
}

static NSDictionary *readTextMeta(NSString *path) {
  NSString *text = [NSString stringWithContentsOfFile:path encoding:NSUTF8StringEncoding error:nil];
  if (!text.length) return @{};
  NSMutableDictionary *out = [NSMutableDictionary dictionary];
  for (NSString *line in [text componentsSeparatedByCharactersInSet:
                             [NSCharacterSet newlineCharacterSet]]) {
    NSRange eq = [line rangeOfString:@"="];
    if (eq.location == NSNotFound) continue;
    NSString *key = [[line substringToIndex:eq.location]
        stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceCharacterSet]];
    NSString *value = [[line substringFromIndex:eq.location + 1]
        stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceCharacterSet]];
    if (key.length && value.length) out[key] = value;
  }
  return out;
}

static atomic_bool importing = false;

static void importLive(NSString *rawName, NSString *jpgName) {
  NSString *rawPath = [kInbox stringByAppendingPathComponent:rawName];
  NSString *jpgPath = [kInbox stringByAppendingPathComponent:jpgName];
  NSData *raw = [NSData dataWithContentsOfFile:rawPath];
  NSData *jpeg = [NSData dataWithContentsOfFile:jpgPath];
  NSString *pcmPath = [[rawPath stringByDeletingPathExtension] stringByAppendingPathExtension:@"pcm"];
  NSData *pcm = [NSData dataWithContentsOfFile:pcmPath];
  if (pcm) [[NSFileManager defaultManager] removeItemAtPath:pcmPath error:nil];
  NSString *metaPath = [[rawPath stringByDeletingPathExtension] stringByAppendingPathExtension:@"meta"];
  NSDictionary *meta = readTextMeta(metaPath);
  NSString *make = [meta[@"make"] isKindOfClass:[NSString class]] ? meta[@"make"] : @"Apple";
  NSString *model = [meta[@"model"] isKindOfClass:[NSString class]] ? meta[@"model"] : @"iPhone 16 Pro";
  NSString *software = [meta[@"software"] isKindOfClass:[NSString class]]
      ? meta[@"software"] : @"F18droid virtual camera";
  if (raw.length < 24 || jpeg.length == 0) { importing = NO; return; }
  const uint8_t *h = raw.bytes;
  uint32_t magic = rd32(h), w = rd32(h + 4), ht = rd32(h + 8), fps = rd32(h + 12), count = rd32(h + 16);
  int pre = (int)rd32(h + 20);
  int headerLen = raw.length >= 28 ? 28 : 24;
  int orientation = headerLen == 28 ? (int)rd32(h + 24) : 6;
  if (orientation < 1 || orientation > 8) orientation = 1;
  if (pre < 0 || pre >= (int)count) pre = (int)count / 2;
  if (magic != 0x4556494c || w != 480 || ht != 360 || fps < 8 || fps > 30 || count < 6 || count > 120 ||
      raw.length < (NSUInteger)headerLen + (NSUInteger)count * 480 * 360 * 3 / 2) {
    appendStatus([NSString stringWithFormat:@"%@ fail-live file=%@ reason=bad_header", timestamp(), rawName]);
    importing = NO;
    return;
  }
  ensureAuthorized(^(BOOL allowed) {
    if (!allowed) {
      appendStatus([NSString stringWithFormat:@"%@ fail-live file=%@ reason=not_authorized", timestamp(), rawName]);
      importing = NO;
      return;
    }
    NSString *uuid = [[NSUUID UUID] UUIDString];
    NSString *movPath = writeLiveMovie(raw, kInbox, (int)w, (int)ht, (int)fps, (int)count, pre, pcm,
                                       uuid, orientation, make, model, software);
    NSString *stillPath = movPath ? writeLiveJpeg(jpeg, kInbox, uuid, orientation, make, model, software) : nil;
    if (!movPath || !stillPath) {
      appendStatus([NSString stringWithFormat:@"%@ fail-live file=%@ reason=encode_failed", timestamp(), rawName]);
      if (movPath) [[NSFileManager defaultManager] removeItemAtPath:movPath error:nil];
      if (stillPath) [[NSFileManager defaultManager] removeItemAtPath:stillPath error:nil];
      importing = NO;
      return;
    }
    NSString *stem = [rawName stringByDeletingPathExtension];
    __block NSString *ident = nil;
    [[PHPhotoLibrary sharedPhotoLibrary] performChanges:^{
      PHAssetCreationRequest *req = [PHAssetCreationRequest creationRequestForAsset];
      PHAssetResourceCreationOptions *po = [PHAssetResourceCreationOptions new];
      po.originalFilename = [stem stringByAppendingString:@".JPG"];
      po.uniformTypeIdentifier = @"public.jpeg";
      [req addResourceWithType:PHAssetResourceTypePhoto fileURL:[NSURL fileURLWithPath:stillPath] options:po];
      PHAssetResourceCreationOptions *vo = [PHAssetResourceCreationOptions new];
      vo.originalFilename = [stem stringByAppendingString:@".MOV"];
      vo.uniformTypeIdentifier = @"com.apple.quicktime-movie";
      [req addResourceWithType:PHAssetResourceTypePairedVideo fileURL:[NSURL fileURLWithPath:movPath] options:vo];
      ident = req.placeholderForCreatedAsset.localIdentifier;
    } completionHandler:^(BOOL success, NSError *error) {
      NSString *doneDir = [kInbox stringByAppendingPathComponent:@"done"];
      [[NSFileManager defaultManager] createDirectoryAtPath:doneDir withIntermediateDirectories:YES attributes:nil error:nil];
      BOOL live = NO;
      if (success && ident.length) {
        PHAsset *asset = [PHAsset fetchAssetsWithLocalIdentifiers:@[ident] options:nil].firstObject;
        live = asset && (asset.mediaSubtypes & PHAssetMediaSubtypePhotoLive) != 0;
      }
      if (success) {
        [[NSFileManager defaultManager] moveItemAtPath:stillPath toPath:[doneDir stringByAppendingPathComponent:stillPath.lastPathComponent] error:nil];
        [[NSFileManager defaultManager] moveItemAtPath:rawPath toPath:[doneDir stringByAppendingPathComponent:rawName] error:nil];
        [[NSFileManager defaultManager] moveItemAtPath:jpgPath toPath:[doneDir stringByAppendingPathComponent:jpgName] error:nil];
        [[NSFileManager defaultManager] moveItemAtPath:movPath toPath:[doneDir stringByAppendingPathComponent:movPath.lastPathComponent] error:nil];
        if ([[NSFileManager defaultManager] fileExistsAtPath:metaPath])
          [[NSFileManager defaultManager] moveItemAtPath:metaPath toPath:[doneDir stringByAppendingPathComponent:metaPath.lastPathComponent] error:nil];
        NSString *liveStem = stem;
        NSRange us = [liveStem rangeOfString:@"_" options:NSBackwardsSearch];
        if (us.location != NSNotFound) {
          NSString *suffix = [liveStem substringFromIndex:us.location + 1];
          NSString *dupTail = [NSString stringWithFormat:@"_%@.heic", suffix.lowercaseString];
          for (NSString *inboxName in [[NSFileManager defaultManager] contentsOfDirectoryAtPath:kInbox error:nil]) {
            NSString *lower = inboxName.lowercaseString;
            if ([lower hasPrefix:@"img_"] && [lower hasSuffix:dupTail]) {
              NSString *src = [kInbox stringByAppendingPathComponent:inboxName];
              NSString *dst = [doneDir stringByAppendingPathComponent:[@"superseded-" stringByAppendingString:inboxName]];
              [[NSFileManager defaultManager] removeItemAtPath:dst error:nil];
              [[NSFileManager defaultManager] moveItemAtPath:src toPath:dst error:nil];
              appendStatus([NSString stringWithFormat:@"%@ superseded-duplicate file=%@ by=%@",
                            timestamp(), inboxName, rawName]);
            }
          }
        }
        appendStatus([NSString stringWithFormat:@"%@ ok live file=%@ frames=%u jpeg=%lu mov=%llu live=%d orientation=%d make=%@ model=%@ asset=%@",
                      timestamp(), rawName, count, (unsigned long)jpeg.length,
                      [[[NSFileManager defaultManager] attributesOfItemAtPath:[doneDir stringByAppendingPathComponent:movPath.lastPathComponent] error:nil][NSFileSize] unsignedLongLongValue],
                      live ? 1 : 0, orientation, make, model, ident ?: @"-"]);
      } else {
        [[NSFileManager defaultManager] removeItemAtPath:movPath error:nil];
        [[NSFileManager defaultManager] removeItemAtPath:stillPath error:nil];
        appendStatus([NSString stringWithFormat:@"%@ fail-live file=%@ error=%@", timestamp(), rawName,
                      error.localizedDescription ?: @"unknown"]);
      }
      importing = NO;
    }];
  });
}

// For new captures Camera's native persistence callback creates "claimed"
// only after identifying the exact Fig frame and checking the staged JPEG.
// JPEG and video never become separate Photos transactions.
static BOOL journalAsset(NSString *path, NSString *identifier) {
  if (!identifier.length ||
      ![identifier writeToFile:path atomically:YES encoding:NSUTF8StringEncoding error:nil]) return NO;
  NSFileHandle *journal = [NSFileHandle fileHandleForWritingAtPath:path];
  if (!journal) return NO;
  [journal synchronizeFile];
  [journal closeFile];
  return YES;
}

static void submitOwnedShot(NSString *shot, NSString *name, NSString *still, NSString *movie) {
  NSString *journal = [shot stringByAppendingPathComponent:@"submitted"];
  NSString *finished = [shot stringByAppendingPathComponent:@"finished"];
  NSFileManager *fm = [NSFileManager defaultManager];
  NSString *dateString = [NSString stringWithContentsOfFile:[shot stringByAppendingPathComponent:@"date"]
                                                 encoding:NSASCIIStringEncoding error:nil];
  NSDate *created = dateString.longLongValue > 0 ?
      [NSDate dateWithTimeIntervalSince1970:dateString.longLongValue / 1000.0] : nil;
  __block NSString *identifier = nil;
  __block BOOL journaled = NO;
  [[PHPhotoLibrary sharedPhotoLibrary] performChanges:^{
    PHAssetCreationRequest *request = [PHAssetCreationRequest creationRequestForAsset];
    identifier = request.placeholderForCreatedAsset.localIdentifier;
    journaled = journalAsset(journal, identifier);
    if (!journaled) return;
    if (created) request.creationDate = created;
    PHAssetResourceCreationOptions *photo = [PHAssetResourceCreationOptions new];
    photo.originalFilename = [name stringByAppendingString:@".JPG"];
    photo.uniformTypeIdentifier = @"public.jpeg";
    [request addResourceWithType:PHAssetResourceTypePhoto fileURL:[NSURL fileURLWithPath:still] options:photo];
    if (movie) {
      PHAssetResourceCreationOptions *video = [PHAssetResourceCreationOptions new];
      video.uniformTypeIdentifier = @"com.apple.quicktime-movie";
      video.originalFilename = [name stringByAppendingString:@".MOV"];
      [request addResourceWithType:PHAssetResourceTypePairedVideo fileURL:[NSURL fileURLWithPath:movie] options:video];
    }
  } completionHandler:^(BOOL success, NSError *error) {
    if (success && journaled) {
      PHAsset *asset = [PHAsset fetchAssetsWithLocalIdentifiers:@[identifier] options:nil].firstObject;
      BOOL live = (asset.mediaSubtypes & PHAssetMediaSubtypePhotoLive) != 0;
      BOOL completed = [identifier writeToFile:finished atomically:YES encoding:NSUTF8StringEncoding error:nil];
      if (completed && asset) {
        // Only importer staging files are disposable here. The published Photos
        // asset and its resources belong to Photos after the successful commit.
        for (NSString *file in @[@"clip.raw", @"clip.pcm", @"clip.meta", @"still.jpg"])
          [fm removeItemAtPath:[shot stringByAppendingPathComponent:file] error:nil];
        if (movie) {
          [fm removeItemAtPath:movie error:nil];
          [fm removeItemAtPath:still error:nil];
        }
      }
      appendStatus([NSString stringWithFormat:@"%@ owned commit shot=%@ asset=%@ live=%d",
                    timestamp(), shot.lastPathComponent, identifier, live]);
    } else if (movie && journaled &&
               [@"" writeToFile:[shot stringByAppendingPathComponent:@"static"]
                     atomically:YES encoding:NSUTF8StringEncoding error:nil] &&
               [fm removeItemAtPath:journal error:nil]) {
      // Photos explicitly rejected the entire pair. Submit only the durable
      // recovery JPEG. A crash with an outstanding journal stays recoverable
      // and is never treated as a proven rejection.
      appendStatus([NSString stringWithFormat:@"%@ owned pair rejected shot=%@; using recovery JPEG",
                    timestamp(), shot.lastPathComponent]);
      submitOwnedShot(shot, name, [shot stringByAppendingPathComponent:@"still.jpg"], nil);
      return;
    } else {
      appendStatus([NSString stringWithFormat:@"%@ owned save deferred shot=%@ recovery=still.jpg error=%@",
                    timestamp(), shot.lastPathComponent, error.localizedDescription ?: @"journal"]);
      [@"preserved" writeToFile:finished atomically:YES encoding:NSUTF8StringEncoding error:nil];
    }
    importing = NO;
  }];
}

static void importOwnedShot(NSString *shot, BOOL allowLive) {
  NSString *backup = [shot stringByAppendingPathComponent:@"still.jpg"];
  NSString *name = [@"Live_" stringByAppendingString:shot.lastPathComponent];
  ensureAuthorized(^(BOOL allowed) {
    if (!allowed) {
      importing = NO;
      return;
    }
    NSString *rawPath = [shot stringByAppendingPathComponent:@"clip.raw"];
    NSData *raw = allowLive ? [NSData dataWithContentsOfFile:rawPath] : nil;
    const uint8_t *h = raw.bytes;
    NSString *still = nil, *movie = nil;
    if (raw.length >= 28) {
      uint32_t w = rd32(h + 4), ht = rd32(h + 8), fps = rd32(h + 12), count = rd32(h + 16);
      uint32_t pre = rd32(h + 20), orientation = rd32(h + 24);
      if (rd32(h) == 0x4556494c && w == 480 && ht == 360 && fps >= 8 && fps <= 30 &&
          count >= 6 && count <= 120 && pre < count && orientation >= 1 && orientation <= 8 &&
          raw.length >= 28 + (NSUInteger)count * 480 * 360 * 3 / 2) {
        NSDictionary *meta = readTextMeta([shot stringByAppendingPathComponent:@"clip.meta"]);
        NSString *uuid = NSUUID.UUID.UUIDString;
        NSData *pcm = [NSData dataWithContentsOfFile:[shot stringByAppendingPathComponent:@"clip.pcm"]];
        movie = writeLiveMovie(raw, shot, w, ht, fps, count, pre, pcm, uuid, orientation,
                               meta[@"make"] ?: @"Apple", meta[@"model"] ?: @"iPhone",
                               meta[@"software"] ?: @"F18droid virtual camera");
        if (movie)
          still = writeLiveJpeg([NSData dataWithContentsOfFile:backup], shot, uuid, orientation,
                                meta[@"make"] ?: @"Apple", meta[@"model"] ?: @"iPhone",
                               meta[@"software"] ?: @"F18droid virtual camera");
      }
    }
    submitOwnedShot(shot, name, still ?: backup, still ? movie : nil);
  });
}

static BOOL pollOwnedShots(void) {
  NSString *directory = @IDROID_LIVE_SHOT_DIR;
  NSFileManager *fm = [NSFileManager defaultManager];
  for (NSString *name in [fm contentsOfDirectoryAtPath:directory error:nil]) {
    if (!liveShotValidID(name.UTF8String, name.length)) continue;
    NSString *shot = [directory stringByAppendingPathComponent:name];
    if ([fm fileExistsAtPath:[shot stringByAppendingPathComponent:@"finished"]] ||
        [fm fileExistsAtPath:[shot stringByAppendingPathComponent:@"submitted"]]) continue;
    NSString *claim = [shot stringByAppendingPathComponent:@"claimed"];
    NSDate *claimedAt = [fm attributesOfItemAtPath:claim error:nil][NSFileModificationDate];
    if (!claimedAt || ![fm isReadableFileAtPath:[shot stringByAppendingPathComponent:@"still.jpg"]]) continue;
    BOOL still = [fm fileExistsAtPath:[shot stringByAppendingPathComponent:@"static"]];
    BOOL ready = [fm fileExistsAtPath:[shot stringByAppendingPathComponent:@"clip.raw"]];
    if (!ready && !still && -claimedAt.timeIntervalSinceNow < 8) continue;
    importing = YES;
    importOwnedShot(shot, ready && !still);
    return YES;
  }
  return NO;
}

static void pollInbox(void) {
  if (importing || pollOwnedShots()) return;
  NSFileManager *fm = [NSFileManager defaultManager];
  NSError *err = nil;
  NSArray<NSString *> *names = [fm contentsOfDirectoryAtPath:kInbox error:&err];
  if (!names) return;
  names = [names sortedArrayUsingSelector:@selector(compare:)];
  NSMutableArray<NSString *> *ready = [NSMutableArray array];
  NSString *liveRaw = nil, *liveJpg = nil;
  // Find a ready Live pair first so a same-shutter Host HEIC cannot be imported before it.
  for (NSString *name in names) {
    if ([name hasPrefix:@"."] || [name isEqualToString:@"status.log"] || [name isEqualToString:@"daemon.ready"])
      continue;
    if (![name.lowercaseString hasSuffix:@".raw"] || ![name.lowercaseString hasPrefix:@"live_"]) continue;
    NSString *path = [kInbox stringByAppendingPathComponent:name];
    NSDictionary *attrs = [fm attributesOfItemAtPath:path error:nil];
    if (!attrs || [attrs[NSFileSize] longLongValue] <= 0) continue;
    NSDate *mtime = attrs[NSFileModificationDate];
    if (mtime && -[mtime timeIntervalSinceNow] < 0.3) continue;
    NSString *jpg = [[name stringByDeletingPathExtension] stringByAppendingString:@".jpg"];
    if ([fm fileExistsAtPath:[kInbox stringByAppendingPathComponent:jpg]]) {
      liveRaw = name; liveJpg = jpg; break;
    }
  }
  NSString *liveSuffix = nil;
  if (liveRaw) {
    NSString *stem = [liveRaw stringByDeletingPathExtension];
    NSRange us = [stem rangeOfString:@"_" options:NSBackwardsSearch];
    if (us.location != NSNotFound) liveSuffix = [stem substringFromIndex:us.location + 1];
  }
  NSString *duplicateHeic = liveSuffix
      ? [NSString stringWithFormat:@"_%@.heic", liveSuffix.lowercaseString] : nil;
  for (NSString *name in names) {
    if ([name hasPrefix:@"."] || [name isEqualToString:@"status.log"] || [name isEqualToString:@"daemon.ready"])
      continue;
    NSString *lower = name.lowercaseString;
    NSString *path = [kInbox stringByAppendingPathComponent:name];
    NSDictionary *attrs = [fm attributesOfItemAtPath:path error:nil];
    if (!attrs || [attrs[NSFileSize] longLongValue] <= 0) continue;
    NSDate *mtime = attrs[NSFileModificationDate];
    if (mtime && -[mtime timeIntervalSinceNow] < 0.3) continue;
    if ([lower hasSuffix:@".raw"]) continue;
    if ([lower hasSuffix:@".heic"] && duplicateHeic &&
        [lower hasPrefix:@"img_"] && [lower hasSuffix:duplicateHeic]) {
      // The same shutter already produced a Live pair; keep only that one asset.
      continue;
    }
    if ([lower hasSuffix:@".heic"] || [lower hasSuffix:@".jpg"] || [lower hasSuffix:@".jpeg"]) {
      // Live JPEGs are staging inputs. Only the final .raw publication
      // makes the pair visible to the importer.
      if ([lower hasPrefix:@"live_"]) continue;
      [ready addObject:name];
    }
  }
  if (liveRaw && liveJpg) {
    importing = YES;
    importLive(liveRaw, liveJpg);
    return;
  }
  if (ready.count == 0) return;
  importing = YES;
  NSString *name = ready.firstObject;
  NSString *path = [kInbox stringByAppendingPathComponent:name];
  NSData *data = [NSData dataWithContentsOfFile:path];
  if (!data.length) { importing = NO; return; }
  NSString *lower = name.lowercaseString;
  NSString *uti = [lower hasSuffix:@".heic"] ? @"public.heic" : @"public.jpeg";
  ensureAuthorized(^(BOOL allowed) {
    if (!allowed) {
      appendStatus([NSString stringWithFormat:@"%@ fail file=%@ reason=not_authorized", timestamp(), name]);
      importing = NO;
      return;
    }
    [[PHPhotoLibrary sharedPhotoLibrary] performChanges:^{
      PHAssetCreationRequest *req = [PHAssetCreationRequest creationRequestForAsset];
      PHAssetResourceCreationOptions *opt = [PHAssetResourceCreationOptions new];
      opt.uniformTypeIdentifier = uti;
      opt.originalFilename = name;
      [req addResourceWithType:PHAssetResourceTypePhoto data:data options:opt];
    } completionHandler:^(BOOL success, NSError *error) {
      NSString *doneDir = [kInbox stringByAppendingPathComponent:@"done"];
      [[NSFileManager defaultManager] createDirectoryAtPath:doneDir withIntermediateDirectories:YES attributes:nil error:nil];
      if (success) {
        NSString *dst = [doneDir stringByAppendingPathComponent:name];
        [[NSFileManager defaultManager] removeItemAtPath:dst error:nil];
        [[NSFileManager defaultManager] moveItemAtPath:path toPath:dst error:nil];
        appendStatus([NSString stringWithFormat:@"%@ ok file=%@ bytes=%lu", timestamp(), name,
                      (unsigned long)data.length]);
      } else {
        appendStatus([NSString stringWithFormat:@"%@ fail file=%@ error=%@", timestamp(), name,
                      error.localizedDescription ?: @"unknown"]);
        NSString *bad = [kInbox stringByAppendingPathComponent:[@"failed-" stringByAppendingString:name]];
        [[NSFileManager defaultManager] moveItemAtPath:path toPath:bad error:nil];
      }
      importing = NO;
    }];
  });
}

int main(int argc, char **argv) {
  @autoreleasepool {
    NSFileManager *fm = [NSFileManager defaultManager];
    [fm createDirectoryAtPath:kInbox withIntermediateDirectories:YES attributes:nil error:nil];
    if (![fm fileExistsAtPath:[kInbox stringByAppendingPathComponent:@"daemon.ready"]]) {
      [[NSString stringWithFormat:@"pid=%d %@", getpid(), timestamp()]
          writeToFile:[kInbox stringByAppendingPathComponent:@"daemon.ready"]
           atomically:YES encoding:NSUTF8StringEncoding error:nil];
    }
    appendStatus([NSString stringWithFormat:@"%@ daemon start pid=%d uid=%d", timestamp(), getpid(), getuid()]);
    ensureAuthorized(^(BOOL allowed) {
      appendStatus([NSString stringWithFormat:@"%@ daemon polling allowed=%d", timestamp(), allowed]);
    });
    dispatch_queue_t q = dispatch_queue_create("dev.idroid.photoimportd.poll", DISPATCH_QUEUE_SERIAL);
    dispatch_source_t timer = dispatch_source_create(DISPATCH_SOURCE_TYPE_TIMER, 0, 0, q);
    dispatch_source_set_timer(timer, dispatch_time(DISPATCH_TIME_NOW, 0),
                              300ull * NSEC_PER_MSEC, 100ull * NSEC_PER_MSEC);
    dispatch_source_set_event_handler(timer, ^{ pollInbox(); });
    dispatch_resume(timer);
    dispatch_main();
  }
  return 0;
}
