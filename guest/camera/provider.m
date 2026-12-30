// SPDX-License-Identifier: GPL-3.0-or-later
// Private class layouts, stream properties and callback signatures were
// observed at the provider boundary on the iPhone14,7 guest.
#include <Accelerate/Accelerate.h>
#include <CoreFoundation/CoreFoundation.h>
#include <CoreMedia/CMFormatDescription.h>
#include <CoreMedia/CMSync.h>
#include <CoreVideo/CoreVideo.h>
#import "LiveShot.h"
#import <Foundation/Foundation.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdarg.h>
#include <stdlib.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#include "base.h"
#include "encoder.h"
#include "nv12.h"

extern bool cameraEncoderStarting(void);


#ifndef IDROID_CAMERA_PROFILE_PATH
#define IDROID_CAMERA_PROFILE_PATH \
  "/System/Library/PrivateFrameworks/CMCapture.framework/D27/AVCaptureSession.plist"
#define IDROID_CAMERA_PROFILE_PATH_D93 \
  "/System/Library/PrivateFrameworks/CMCapture.framework/D93/AVCaptureSession.plist"
// D27 and D93 ship only their own board's profile. Choose it at runtime so one provider
// preload serves the single guest that is installed (D27 keeps the historical path).
static const char *idroidCameraProfilePath(void) {
  static int checked = 0;
  static int d93 = 0;
  if (!checked) {
    d93 = access(IDROID_CAMERA_PROFILE_PATH_D93, R_OK) == 0;
    checked = 1;
  }
  return d93 ? IDROID_CAMERA_PROFILE_PATH_D93 : IDROID_CAMERA_PROFILE_PATH;
}
#else
// Host tests compile with an explicit profile path.
static const char *idroidCameraProfilePath(void) {
  return IDROID_CAMERA_PROFILE_PATH;
}
#endif

static int cameraDiagPreloaded = 0;

/* R117-CAMERA-10.1 diagnostics: read-only instrumentation for the silent failure paths.
   No production decision depends on these values. */
static unsigned long long cameraDiagCreateCount = 0;

static unsigned long long camera_diag_now_ms(void) {
  struct timeval tv;
  if (gettimeofday(&tv, NULL) != 0) return 0;
  return (unsigned long long)tv.tv_sec * 1000ULL + (unsigned long long)tv.tv_usec / 1000ULL;
}

static unsigned long long camera_diag_thread_id(void) {
  return (unsigned long long)(uintptr_t)pthread_self();
}

static int camera_diag_create_exit(int status) {
  fprintf(stderr, "camera-diag: ISPCreate exit status=%d\n", status);
  return status;
}

#define TORCH_DEVICE "/dev/idroid-torch"
#define TORCH_REQUEST_MAGIC 0x52544449u /* 'IDTR' */
#define TORCH_STATUS_MAGIC 0x53544449u  /* 'IDTS' */
#define TORCH_REQUEST_OFF 0u
#define TORCH_REQUEST_ON 1u
#define TORCH_FLAG_AVAILABLE (1u << 0)
#define TORCH_FLAG_ON (1u << 1)
#define TORCH_FLAG_HAS_FLASH (1u << 2)
#define TORCH_FLAG_KNOWN (1u << 3)
#define TORCH_FLAG_BRIDGE_ENABLED (1u << 4)

#define CAMERA_CMD_STILL_FLASH_OFF 1u
#define CAMERA_CMD_STILL_FLASH_ON 3u
#define CAMERA_CMD_STILL_FLASH_AUTO 4u
#define CAMERA_CMD_ENABLE_SCENE_META 5u
#define CAMERA_FRAME_TAG_SCENE_META 2u
#define SCENE_META_AE_STABLE (1u << 0)
#define SCENE_META_AE_LIMITS_REACHED (1u << 1)
#define SCENE_META_DARK_SCENE (1u << 2)

struct __attribute__((packed)) SceneMeta {
  uint32_t flags;
  int32_t lux;
  float normalizedSnr;
  float exposureTimeSec;
  int32_t agc;
};

struct __attribute__((packed)) TorchRequest {
  uint32_t magic;
  uint32_t on;
  float level;
};

struct __attribute__((packed)) TorchStatus {
  uint32_t magic;
  uint32_t flags;
  uint32_t max_strength;
  float level;
};

extern const void *FigCaptureDeviceGetClassID(void),
    *FigCaptureStreamGetClassID(void);

struct StreamState {
  pthread_mutex_t lock;
  pthread_cond_t done;
  bool lockInit;
  NSMutableDictionary *properties;
  bool hasStillOutput;
  bool outputsChanged;
  int width, height;
  bool front;
  /* The kernel device the stream opens (its byte to the app: 5 back, 6 ultra wide, 7 front),
     the Fig port type and the profile's uniqueName (fwprep's iDroidStream, iDroidPortType). */
  const char *device;
  CFStringRef port;
  CFStringRef unique;
  int control; /* fd + 1 while active, zero-initialized by Core Media */
  uint8_t bias, point, focusPoint, exposurePoint;
  uint16_t cropWidth, cropHeight;
  int torchFd; /* /dev/idroid-torch fd + 1 while active */
  float torchLevel;
  bool torchConfirmedOn;
  uint64_t torchOnDeadlineNs;
  bool torchStatusValid;
  struct TorchStatus torchStatus;
  uint64_t torchGen;
  uint64_t session;
  bool pumping;
  pthread_t pumpThread;
  bool hasPumpThread;
  struct SceneMeta sceneMeta;
};

static uint64_t torch_now_ns(void) {
  struct timespec ts;
  if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
  return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static bool torch_read_status(int fd, struct TorchStatus *out) {
  bool got = false;
  for (;;) {
    struct TorchStatus st;
    ssize_t n;
    do {
      n = read(fd, &st, sizeof(st));
    } while (n < 0 && errno == EINTR);
    if (n != (ssize_t)sizeof(st)) break;
    if (st.magic == TORCH_STATUS_MAGIC) {
      if (out) *out = st;
      got = true;
    }
  }
  return got;
}

static void torch_reconcile_status_locked(struct StreamState *state,
                                          const struct TorchStatus *st,
                                          uint64_t now) {
  state->torchStatus = *st;
  state->torchStatusValid = true;
  const bool usable = (st->flags & TORCH_FLAG_HAS_FLASH) &&
                      (st->flags & TORCH_FLAG_AVAILABLE);
  if (!usable) {
    state->torchLevel = 0.0f;
    state->torchConfirmedOn = false;
    state->torchOnDeadlineNs = 0;
    return;
  }
  if (st->flags & TORCH_FLAG_ON) {
    if (state->torchLevel > 0.0f) state->torchConfirmedOn = true;
    return;
  }
  if (state->torchLevel > 0.0f &&
      (state->torchConfirmedOn || now >= state->torchOnDeadlineNs)) {
    state->torchLevel = 0.0f;
    state->torchConfirmedOn = false;
    state->torchOnDeadlineNs = 0;
  }
}

static void torch_drain_locked(struct StreamState *state, int fd) {
  const uint64_t now = torch_now_ns();
  for (;;) {
    struct TorchStatus st;
    ssize_t n;
    do {
      n = read(fd, &st, sizeof(st));
    } while (n < 0 && errno == EINTR);
    if (n == 0) {
      state->torchLevel = 0.0f;
      state->torchConfirmedOn = false;
      state->torchOnDeadlineNs = 0;
      break;
    }
    if (n != (ssize_t)sizeof(st)) break;
    if (st.magic == TORCH_STATUS_MAGIC)
      torch_reconcile_status_locked(state, &st, now);
  }
  if (state->torchLevel > 0.0f && !state->torchConfirmedOn &&
      state->torchStatusValid && !(state->torchStatus.flags & TORCH_FLAG_ON) &&
      now >= state->torchOnDeadlineNs) {
    state->torchLevel = 0.0f;
    state->torchOnDeadlineNs = 0;
  }
}

static bool torch_status_supports_flash(const struct TorchStatus *st) {
  // Once the host has reported hardware capability, follow TORCH_FLAG_HAS_FLASH.
  // Before the first Android report arrives, advertise TorchLevel only when the
  // host torch listener (--torch-socket) is actually active; suppress it when disabled.
  if (st->flags & TORCH_FLAG_KNOWN)
    return (st->flags & TORCH_FLAG_HAS_FLASH) != 0;
  return (st->flags & TORCH_FLAG_BRIDGE_ENABLED) != 0;
}

static bool torch_host_has_flash(struct StreamState *state) {
  if (state->front || !state->lockInit) return false;
  pthread_mutex_lock(&state->lock);
  if (state->torchFd) {
    torch_drain_locked(state, state->torchFd - 1);
    if (state->torchStatusValid) {
      bool has = torch_status_supports_flash(&state->torchStatus);
      pthread_mutex_unlock(&state->lock);
      return has;
    }
  }
  pthread_mutex_unlock(&state->lock);

  int fd = open(TORCH_DEVICE, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
  if (fd < 0) return false;
  struct pollfd pfd = {fd, POLLIN, 0};
  int pr;
  do {
    pr = poll(&pfd, 1, 20);
  } while (pr < 0 && errno == EINTR);
  struct TorchStatus st;
  bool ok = torch_read_status(fd, &st);
  close(fd);
  return ok && torch_status_supports_flash(&st);
}

static bool torch_send_request(int fd, uint32_t on, float level) {
  struct TorchRequest req = {TORCH_REQUEST_MAGIC, on, level};
  ssize_t n;
  do {
    n = send(fd, &req, sizeof(req), MSG_DONTWAIT);
  } while (n < 0 && errno == EINTR);
  return n == (ssize_t)sizeof(req);
}

static int torch_set_level(struct StreamState *state, CFTypeRef v) {
  if (state->front) return -12784;
  if (!state->lockInit) return -12780;
  if (!v || ![(id)v isKindOfClass:[NSNumber class]]) return -12780;
  float level = [(NSNumber *)v floatValue];
  if (isnan(level) || isinf(level) || level < 0.0f || level > 1.0f) return -12780;

  if (level <= 0.0f) {
    int fd = -1;
    pthread_mutex_lock(&state->lock);
    state->torchGen++;
    if (state->torchFd) {
      fd = state->torchFd - 1;
      torch_drain_locked(state, fd);
      (void)torch_send_request(fd, TORCH_REQUEST_OFF, 0.0f);
      state->torchFd = 0;
    }
    state->torchLevel = 0.0f;
    state->torchConfirmedOn = false;
    state->torchOnDeadlineNs = 0;
    state->torchStatusValid = false;
    pthread_mutex_unlock(&state->lock);
    if (fd >= 0) {
      close(fd);
      return 0;
    }
    return torch_host_has_flash(state) ? 0 : -12784;
  }

  pthread_mutex_lock(&state->lock);
  int fd = state->torchFd ? state->torchFd - 1 : -1;
  uint64_t gen = state->torchGen;
  int closeFd = -1;
  if (fd < 0) {
    pthread_mutex_unlock(&state->lock);
    int openedFd = open(TORCH_DEVICE, O_RDWR | O_CLOEXEC | O_NONBLOCK);
    if (openedFd < 0) return -12780;
    struct pollfd pfd = {openedFd, POLLIN, 0};
    int pr;
    do {
      pr = poll(&pfd, 1, 20);
    } while (pr < 0 && errno == EINTR);
    struct TorchStatus openedStatus;
    bool openedStatusValid = torch_read_status(openedFd, &openedStatus);

    pthread_mutex_lock(&state->lock);
    if (state->torchGen != gen) {
      // A concurrent OFF or stream stop superseded this ON while opening.
      pthread_mutex_unlock(&state->lock);
      close(openedFd);
      return -12780;
    }
    if (state->torchFd) {
      fd = state->torchFd - 1;
      closeFd = openedFd;
    } else {
      fd = openedFd;
      state->torchFd = fd + 1;
      state->torchStatusValid = openedStatusValid;
      if (openedStatusValid) state->torchStatus = openedStatus;
    }
  }

  torch_drain_locked(state, fd);
  if (state->torchStatusValid &&
      (!(state->torchStatus.flags & TORCH_FLAG_HAS_FLASH) ||
       !(state->torchStatus.flags & TORCH_FLAG_AVAILABLE))) {
    int err = torch_status_supports_flash(&state->torchStatus) ? -12780 : -12784;
    state->torchFd = 0;
    state->torchLevel = 0.0f;
    state->torchConfirmedOn = false;
    state->torchOnDeadlineNs = 0;
    state->torchStatusValid = false;
    pthread_mutex_unlock(&state->lock);
    close(fd);
    if (closeFd >= 0) close(closeFd);
    return err;
  }
  bool ok = torch_send_request(fd, TORCH_REQUEST_ON, level);
  if (!ok) {
    state->torchFd = 0;
    state->torchLevel = 0.0f;
    state->torchConfirmedOn = false;
    state->torchOnDeadlineNs = 0;
    state->torchStatusValid = false;
    pthread_mutex_unlock(&state->lock);
    close(fd);
    if (closeFd >= 0) close(closeFd);
    return -12780;
  }
  state->torchLevel = level;
  state->torchConfirmedOn =
      state->torchStatusValid && (state->torchStatus.flags & TORCH_FLAG_ON) != 0;
  state->torchOnDeadlineNs = torch_now_ns() + 500000000ULL;
  pthread_mutex_unlock(&state->lock);
  if (closeFd >= 0) close(closeFd);
  return 0;
}

static uint8_t flash_command_for_value(id value) {
  if (!value) return CAMERA_CMD_STILL_FLASH_OFF;
  if ([value isKindOfClass:[NSString class]]) {
    NSString *mode = (NSString *)value;
    if ([mode isEqualToString:@"ForceFlashOn"]) return CAMERA_CMD_STILL_FLASH_ON;
    if ([mode isEqualToString:@"Auto"]) return CAMERA_CMD_STILL_FLASH_AUTO;
    return CAMERA_CMD_STILL_FLASH_OFF;
  }
  if ([value isKindOfClass:[NSNumber class]]) {
    int mode = [(NSNumber *)value intValue];
    if (mode == 1) return CAMERA_CMD_STILL_FLASH_ON;
    if (mode == 2) return CAMERA_CMD_STILL_FLASH_AUTO;
  }
  return CAMERA_CMD_STILL_FLASH_OFF;
}

static int stream_copy(CFTypeRef o, CFStringRef k, CFAllocatorRef a,
                       CFTypeRef *out) {
  (void)a;
  *out = NULL;
  struct StreamState *state = CMBaseObjectGetDerivedStorage(o);
  enum { minFrameRate = 15, maxFrameRate = 30 };
  NSDictionary *empty = [NSDictionary dictionary];
  NSDictionary *configuration =
      @{@"Width" : @(state->width),
        @"Height" : @(state->height),
        @"PixelFormat" : @0x34323076};
  // The Smart Style still graph negotiates additional stream outputs
  // (SecondaryScaler / taps / Metadata) before setting final configurations.
  // Advertise defaults for every output id the client may register; normal
  // still/video graphs still select only PrimaryScaler and StillImage.
  NSArray *outputNames = @[
    @"PrimaryScaler", @"SecondaryScaler", @"IntermediateTap", @"Raw",
    @"StillImage", @"StillImageIntermediateTap", @"StillImageRaw",
    @"Depth", @"PointCloud", @"Metadata"
  ];
  NSMutableDictionary *colorInfo = [NSMutableDictionary dictionary];
  NSMutableDictionary *configs = [NSMutableDictionary dictionary];
  for (NSString *outputName in outputNames) {
    colorInfo[outputName] = empty;
    configs[outputName] = configuration;
  }
  NSDictionary *values = @{
    @"VideoOutputsColorInfo" : colorInfo,
    @"MultipleOutputSupportEnabled" : @YES,
    @"VideoOutputConfigurations" : configs,
    @"VideoOutputHandlers" : [NSDictionary dictionary],
    @"VideoOutputsEnabled" : [NSDictionary dictionary],
    @"MinimumFrameRate" : @(minFrameRate),
    @"MaximumFrameRate" : @(maxFrameRate),

    @"SupportedColorSpaces" : @[ @0 ],
    @"FormatIndex" : @0,
    @"ExposureBias" : @256,
    @"PortType" : (NSString *)state->port,
    @"UniqueID" : (NSString *)state->unique
  };
  if (CFEqual(k, CFSTR("TorchLevel"))) {
    if (!torch_host_has_flash(state)) return -12784;
    pthread_mutex_lock(&state->lock);
    if (state->torchFd) torch_drain_locked(state, state->torchFd - 1);
    float level = state->torchLevel;
    pthread_mutex_unlock(&state->lock);
    *out = CFRetain((CFTypeRef) @(level));
    return 0;
  }
  if (CFEqual(k, CFSTR("FlashMode"))) {
    if (!torch_host_has_flash(state)) return -12784;
    pthread_mutex_lock(&state->lock);
    id mode = state->properties[@"FlashMode"];
    if (!mode) mode = @"ForceFlashOff";
    *out = CFRetain((CFTypeRef)mode);
    pthread_mutex_unlock(&state->lock);
    return 0;
  }
  pthread_mutex_lock(&state->lock);
  id v = state->properties[(NSString *)k];
  if (v) {
    *out = CFRetain((CFTypeRef)v);
    pthread_mutex_unlock(&state->lock);
    return 0;
  }
  if (CFEqual(k, CFSTR("SupportedPropertiesDictionary"))) {
    NSMutableDictionary *props = [NSMutableDictionary dictionary];
    for (NSString *name in values)
      props[name] = [NSDictionary dictionary];
    for (NSString *name in @[@"PixelSize", @"FocalLength", @"LensFNumber"])
      if (state->properties[name]) props[name] = empty;
    pthread_mutex_unlock(&state->lock);
    if (torch_host_has_flash(state)) {
      props[@"TorchLevel"] = [NSDictionary dictionary];
      props[@"FlashMode"] = [NSDictionary dictionary];
    }
    props[@"StillImageCaptureNow"] = [NSDictionary dictionary];
    for (NSString *name in @[@"AEWindowParams", @"AFWindowParams", @"AutoFocusNow"])
      props[name] = empty;
    props[@"SupportedFormatsArray"] = [NSDictionary dictionary];
    *out = CFRetain((CFTypeRef)props);
    return 0;
  }
  pthread_mutex_unlock(&state->lock);
  v = values[(NSString *)k];
  if (v) {
    *out = CFRetain((CFTypeRef)v);
    return 0;
  }
  if (CFEqual(k, CFSTR("SupportedFormatsArray"))) {
    CMFormatDescriptionRef fmt = NULL;
    CMVideoFormatDescriptionCreate(NULL, 0x34323076, state->width, state->height, NULL, &fmt);
    NSDictionary *output = @{
      @"NativeWidth" : @(state->width),
      @"NativeHeight" : @(state->height),
      @"SupportedPixelFormats" : @[ @0x34323076, @0x34323066 ]
    };
    if (fmt) {
      // Keep NV12 first and leave the JPEG/still branch's formats alone.
      NSMutableDictionary *video = [output mutableCopy];
      video[@"SupportedPixelFormats"] = [output[@"SupportedPixelFormats"]
          arrayByAddingObject:@(kCVPixelFormatType_32BGRA)];
      NSMutableDictionary *supportedOutputs = [NSMutableDictionary dictionary];
      for (NSString *outputName in outputNames) {
        supportedOutputs[outputName] = [outputName isEqualToString:@"StillImage"] ? output : video;
      }
      *out = CFRetain((CFTypeRef) @[ @{
        @"SupportedOutputs" : supportedOutputs,
        @"SensorWidth" : @(state->width),
        @"SensorHeight" : @(state->height),
        @"FormatDescription" : (id)fmt,
        @"VideoMaxFrameRate" : @(maxFrameRate),
        @"VideoMinFrameRate" : @(minFrameRate),
        // Without this, AVCaptureDeviceFormat.maxExposureDuration is zero.
        // Round up to whole microseconds; Fig caps it at exactly 1/minFrameRate.
        @"VideoMaxIntegrationTime" : @((1000000 + minFrameRate - 1) / minFrameRate)
      } ]);
      [video release];
      CFRelease(fmt);
    }
  }
  if (!*out) {
    static int unknownLogs;
    if (++unknownLogs <= 240)
      fprintf(stderr, "camera-diag: stream-copy missing key=%s\n", [(NSString *)k UTF8String]);
  }
  return *out ? 0 : -12784;
}
static bool is_output_dictionary_property(CFStringRef k) {
  return CFEqual(k, CFSTR("VideoOutputsEnabled")) ||
         CFEqual(k, CFSTR("VideoOutputHandlers")) ||
         CFEqual(k, CFSTR("VideoOutputConfigurations"));
}

// 22G100 CMCapture writes VideoOutputsEnabled / VideoOutputHandlers /
// VideoOutputConfigurations one outputID at a time (for example
// -[BWMultiStreamCameraSourceNode _registerStreamOutputHandlers] calls
// setProperty:VideoOutputHandlers: ten times with a { outputID: inner } dict).
// Apple's H13ISP.mediacapture consumes only the keys present in each incoming
// dictionary and leaves the other outputs untouched. Replacing the whole
// dictionary loses every earlier output; merge per outputID instead.
static NSDictionary *merge_output_dictionary(NSDictionary *existing,
                                             NSDictionary *incoming) {
  if (!incoming.count) return existing;
  NSMutableDictionary *merged =
      existing ? [[existing mutableCopy] autorelease] : [NSMutableDictionary dictionary];
  for (id key in incoming) {
    if (![key isKindOfClass:[NSString class]]) continue;
    id value = incoming[key];
    if (value == [NSNull null])
      [merged removeObjectForKey:key];
    else
      merged[key] = value;
  }
  return [[merged copy] autorelease];
}

// Under the stream lock. A point carries the PrimaryScaler's source crop
// in delivered pixels (two big-endian shorts). Wait for it on each open.
static void send_command(struct StreamState *state, uint8_t command) {
  if (!state->control || !command) return;
  if (command >= 128 && !state->cropWidth) return;
  uint8_t bytes[] = {command, state->cropWidth >> 8, state->cropWidth & 255,
                     state->cropHeight >> 8, state->cropHeight & 255};
  size_t length = command >= 128 ? sizeof(bytes) : 1;
  int fd = state->control - 1;
  ssize_t n;
  do {
    n = send(fd, bytes, length, MSG_DONTWAIT);
  } while (n < 0 && errno == EINTR);
  // A later shutter must never be consumed as part of a truncated point.
  if (n > 0 && (size_t)n < length) shutdown(fd, SHUT_WR);
}

static void start_controls(struct StreamState *state, int fd) {
  state->control = fd + 1;
  state->cropWidth = state->cropHeight = 0;
  send_command(state, state->bias);
}

static void preview_crop(struct StreamState *state, uint16_t width, uint16_t height) {
  if (state->cropWidth == width && state->cropHeight == height) return;
  state->cropWidth = width;
  state->cropHeight = height;
  send_command(state, state->point);
}

static void send_metering(struct StreamState *state, CFStringRef key, id value) {
  uint8_t command;
  // Observed on 24B156. Fig sends a linear gain (256 at 0 EV, 1024
  // at +2 EV) and windows in thousandths of the delivered frame.
  if (CFEqual(key, CFSTR("AutoFocusNow"))) {
    if ([value isKindOfClass:[NSNumber class]] && [value boolValue])
      send_command(state, state->point);
    return;
  }
  if (CFEqual(key, CFSTR("ExposureBias"))) {
    if (!value) {
      if (state->bias) send_command(state, 96);  // zero EV on the live stream
      state->bias = 0;
      return;
    }
    if (![value isKindOfClass:[NSNumber class]]) return;
    double gain = [value doubleValue];
    if (!isfinite(gain) || gain <= 0) return;
    double ev = log2(gain / 256.0);
    command = 96 + lround(fmax(-5, fmin(5, ev)) * 6);
    if (command == state->bias) return;
  } else if (CFEqual(key, CFSTR("AFWindowParams")) ||
             CFEqual(key, CFSTR("AEWindowParams"))) {
    bool focus = CFEqual(key, CFSTR("AFWindowParams"));
    uint8_t *point = focus ? &state->focusPoint : &state->exposurePoint;
    if (focus && [value isKindOfClass:[NSArray class]]) value = [value firstObject];
    if (!value) {
      *point = 0;
      uint8_t remaining = focus ? state->exposurePoint : state->focusPoint;
      if (state->point == remaining) return;
      state->point = remaining;
      // CameraMetering.CLEAR_POINT has no crop payload and triggers no tap.
      send_command(state, remaining ? remaining : 7);
      return;
    }
    if (![value isKindOfClass:[NSDictionary class]]) return;
    for (NSString *field in @[@"hStart", @"vStart", @"width", @"height"])
      if (![value[field] isKindOfClass:[NSNumber class]]) return;
    double x = [value[@"hStart"] doubleValue], y = [value[@"vStart"] doubleValue];
    double w = [value[@"width"] doubleValue], h = [value[@"height"] doubleValue];
    if (!(x >= 0 && y >= 0 && w > 0 && h > 0 && x + w <= 1000 && y + h <= 1000)) return;
    double u = (x + w / 2) / 1000, v = (y + h / 2) / 1000;
    command = 128 + lround(u * 15) * 8 + lround(v * 7);
    *point = command;
  } else {
    return;
  }
  if (command >= 128) state->point = command;
  else state->bias = command;
  send_command(state, command);
}


static int set(CFTypeRef o, CFStringRef k, CFTypeRef v) {
  if (CFEqual(k, CFSTR("FormatIndex")))
    return [(NSNumber *)v intValue] == 0 ? 0 : -12784;
  struct StreamState *state = CMBaseObjectGetDerivedStorage(o);
  if (CFEqual(k, CFSTR("TorchLevel")))
    return torch_set_level(state, v);
  if (CFEqual(k, CFSTR("FlashMode")) && !torch_host_has_flash(state))
    return -12784;
  if (CFEqual(k, CFSTR("StillImageCaptureNow"))) {
    int err = -12780;
    pthread_mutex_lock(&state->lock);
    NSDictionary *props = state->properties;
    if (state->control && state->hasStillOutput) {
      id flashVal = nil;
      if (v && [(id)v isKindOfClass:[NSDictionary class]]) {
        NSDictionary *opts = (NSDictionary *)v;
        flashVal = opts[@"FlashMode"];
        if (!flashVal) flashVal = opts[@"CMIOFlashMode"];
      }
      if (!flashVal) flashVal = props[@"FlashMode"];
      const uint8_t shutter =
          state->front ? CAMERA_CMD_STILL_FLASH_OFF : flash_command_for_value(flashVal);
      fprintf(stderr, "camera-diag: still-flash opts=%s prop=%s value=%s front=%d cmd=%u\n",
              v ? [[(id)v description] UTF8String] : "nil",
              props[@"FlashMode"] ? [[props[@"FlashMode"] description] UTF8String] : "nil",
              flashVal ? [[(id)flashVal description] UTF8String] : "nil",
              state->front, shutter);
      ssize_t n;
      do {
        n = send(state->control - 1, &shutter, 1, MSG_DONTWAIT);
      } while (n < 0 && errno == EINTR);
      if (n == 1) err = 0;
    }
    pthread_mutex_unlock(&state->lock);
    return err;
  }
  NSString *name = (NSString *)k;
  id old = nil;
  pthread_mutex_lock(&state->lock);
  if (!state->properties)
    state->properties = [[NSMutableDictionary alloc] init];
  const bool outputProperty = is_output_dictionary_property(k);
  if (outputProperty) {
    state->outputsChanged = true;
  } else if (v && CFGetTypeID(v) != CFNumberGetTypeID() && CFGetTypeID(v) != CFBooleanGetTypeID()) {
    fprintf(stderr, "camera-diag: set prop=%s type=%s\n", name.UTF8String,
            CFGetTypeID(v) == CFDictionaryGetTypeID() ? "dict" :
            CFGetTypeID(v) == CFArrayGetTypeID() ? "array" : "other");
  } else {
    fprintf(stderr, "camera-diag: set prop=%s scalar=%s\n", name.UTF8String,
            v ? "yes" : "no");
  }
  send_metering(state, k, (id)v);
  // Keep the removed value alive until after unlocking. Its blocks and pools
  // may release objects that call into the stream. The dictionary owns the new value.
  old = [state->properties[name] retain];
  if (v && outputProperty && CFGetTypeID(v) == CFDictionaryGetTypeID()) {
    NSDictionary *incoming = (NSDictionary *)v;
    state->properties[name] =
        merge_output_dictionary([old isKindOfClass:[NSDictionary class]] ? old : nil,
                                incoming);
    fprintf(stderr,
            "camera-diag: output-set prop=%s keys=%lu total=%lu\n",
            name.UTF8String, (unsigned long)incoming.count,
            (unsigned long)[state->properties[name] count]);
  } else if (v) {
    state->properties[name] = (id)v;
  } else {
    [state->properties removeObjectForKey:name];
  }
  pthread_mutex_unlock(&state->lock);
  [old release];
  return 0;
}
typedef void (^FrameHandler)(CVPixelBufferRef, CMTime);
static int stop_stream(CFTypeRef stream) {
  struct StreamState *state = CMBaseObjectGetDerivedStorage(stream);
  if (!state->lockInit) return 0;
  pthread_mutex_lock(&state->lock);
  state->session++;
  state->torchGen++;
  int fd = state->control ? state->control - 1 : -1;
  state->control = 0;
  // Close the torch descriptor without sending an explicit OFF so ikernel emits
  // ownership-aware RELEASE (preserving a flashlight turned back on from Android).
  int tfd = state->torchFd ? state->torchFd - 1 : -1;
  state->torchFd = 0;
  state->torchLevel = 0.0f;
  state->torchConfirmedOn = false;
  state->torchOnDeadlineNs = 0;
  state->torchStatusValid = false;
  state->hasStillOutput = false;
  pthread_mutex_unlock(&state->lock);
  if (tfd >= 0) close(tfd);
  if (fd >= 0) {
    shutdown(fd, SHUT_RDWR);
    close(fd);
  }
  pthread_mutex_lock(&state->lock);
  while (state->pumping &&
         !(state->hasPumpThread && pthread_equal(pthread_self(), state->pumpThread))) {
    pthread_cond_wait(&state->done, &state->lock);
  }
  pthread_mutex_unlock(&state->lock);
  return 0;
}
static bool scale_nv12(vImage_Buffer planes[2], uint8_t *bytes, size_t width, size_t height,
                       uint16_t *cropW, uint16_t *cropH) {
  const size_t dstWidth = planes[0].width, dstHeight = planes[0].height;
  size_t cropWidth = width, cropHeight = height;
  if (width * dstHeight > height * dstWidth)
    cropWidth = (height * dstWidth / dstHeight) & ~(size_t)1;
  else if (width * dstHeight < height * dstWidth)
    cropHeight = (width * dstHeight / dstWidth) & ~(size_t)1;
  // NV12 shares one CbCr pair among four luma samples. Use the same even origin for both planes.
  const size_t left = ((width - cropWidth) / 2) & ~(size_t)1;
  const size_t top = ((height - cropHeight) / 2) & ~(size_t)1;
  if (!cropWidth || !cropHeight) return false;
  *cropW = cropWidth;
  *cropH = cropHeight;
  vImage_Error err = kvImageNoError;
  for (size_t p = 0; p < 2 && !err; ++p) {
    size_t subsample = p ? 2 : 1;
    uint8_t *plane = p ? bytes + width * height : bytes;
    uint8_t *start = plane + (top / subsample) * width + left;
    vImage_Buffer src = {start, cropHeight / subsample, cropWidth / subsample, width};
    vImage_Buffer dst = planes[p];
    if (src.width == dst.width && src.height == dst.height) {
      for (size_t y = 0; y < src.height; ++y)
        memcpy((uint8_t *)dst.data + y * dst.rowBytes, start + y * width, cropWidth);
    } else {
      err = p ? vImageScale_CbCr8(&src, &dst, NULL, kvImageNoFlags)
              : vImageScale_Planar8(&src, &dst, NULL, kvImageNoFlags);
    }
  }
  return err == kvImageNoError;
}

static bool fill_nv12(CVPixelBufferRef pixel, uint8_t *bytes, size_t width, size_t height,
                      uint16_t *cropW, uint16_t *cropH) {
  if (CVPixelBufferGetPlaneCount(pixel) != 2 || CVPixelBufferLockBaseAddress(pixel, 0))
    return false;
  vImage_Buffer planes[2];
  for (size_t p = 0; p < 2; ++p)
    planes[p] = (vImage_Buffer){CVPixelBufferGetBaseAddressOfPlane(pixel, p),
                                 CVPixelBufferGetHeightOfPlane(pixel, p),
                                 CVPixelBufferGetWidthOfPlane(pixel, p),
                                 CVPixelBufferGetBytesPerRowOfPlane(pixel, p)};
  bool ok = scale_nv12(planes, bytes, width, height, cropW, cropH);
  CVPixelBufferUnlockBaseAddress(pixel, 0);
  return ok;
}

static bool read_all(int fd, void *out, size_t length) {
  uint8_t *p = out;
  while (length) {
    ssize_t n = read(fd, p, length);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) return false;
    p += n;
    length -= n;
  }
  return true;
}

struct FrameSize { uint32_t width, height; };

static bool supported_size(struct FrameSize size) {
  return size.width >= 2 && size.height >= 2 && !((size.width | size.height) & 1) &&
         (uint64_t)size.width * size.height <= 4096 * 3072;
}

// A video-data output may request packed BGRA independently of the viewfinder.
// Convert the wire planes directly at native size. Reuse one pump-local scratch
// buffer for resized outputs so they use the same crop as the NV12 path.
struct NV12Scratch { uint8_t *bytes; size_t capacity; };

static bool fill_bgra(CVPixelBufferRef pixel, uint8_t *bytes, size_t width, size_t height,
                      struct NV12Scratch *scratch, uint16_t *cropW, uint16_t *cropH) {
  size_t w = CVPixelBufferGetWidth(pixel), h = CVPixelBufferGetHeight(pixel);
  vImage_Buffer planes[2] = {{bytes, height, width, width},
                             {bytes + width * height, height / 2, width / 2, width}};
  if (w != width || h != height) {
    if (w > UINT32_MAX || h > UINT32_MAX || !supported_size((struct FrameSize){w, h}))
      return false;
    size_t length = w * h * 3 / 2;
    if (length > scratch->capacity) {
      uint8_t *grown = realloc(scratch->bytes, length);
      if (!grown) return false;
      scratch->bytes = grown;
      scratch->capacity = length;
    }
    uint8_t *data = scratch->bytes;
    planes[0] = (vImage_Buffer){data, h, w, w};
    planes[1] = (vImage_Buffer){data + w * h, h / 2, w / 2, w};
    if (!scale_nv12(planes, bytes, width, height, cropW, cropH)) return false;
  }
  if (CVPixelBufferLockBaseAddress(pixel, 0)) return false;
  bool ok = nv12_to_bgra(planes, pixel, kvImage_YpCbCrToARGBMatrix_ITU_R_601_4, false);
  CVPixelBufferUnlockBaseAddress(pixel, 0);
  return ok;
}

// Fig supplies a handler and pool per enabled output. A video-data consumer
// can have a different pool from the preview. Only StillImage takes tag 1.
// Called with the stream lock held. The pump owns the snapshot during callbacks.
static NSArray *stream_outputs(NSDictionary *props, bool *hasStill, bool starting) {
  NSDictionary *enabled = [props[@"VideoOutputsEnabled"] isKindOfClass:[NSDictionary class]]
                              ? props[@"VideoOutputsEnabled"]
                              : nil;
  NSDictionary *handlers = [props[@"VideoOutputHandlers"] isKindOfClass:[NSDictionary class]]
                               ? props[@"VideoOutputHandlers"]
                               : nil;
  NSDictionary *configs =
      [props[@"VideoOutputConfigurations"] isKindOfClass:[NSDictionary class]]
          ? props[@"VideoOutputConfigurations"]
          : nil;
  NSMutableArray *outputs = [NSMutableArray array];
  *hasStill = false;
  for (NSString *name in enabled) {
    if (![name isKindOfClass:[NSString class]] ||
        ![enabled[name] respondsToSelector:@selector(boolValue)] || ![enabled[name] boolValue])
      continue;
    BOOL still = [name isEqualToString:@"StillImage"];
    BOOL preview = [name isEqualToString:@"PrimaryScaler"];
    id handler = handlers[name];
    id config = configs[name];
    id block = [handler isKindOfClass:[NSDictionary class]] ? handler[@"PixelBufferHandler"] : nil;
    id pool = [config isKindOfClass:[NSDictionary class]] ? config[@"BufferPool"] : nil;
    BOOL handlerReady = block && block != [NSNull null];
    BOOL poolReady = pool && pool != [NSNull null];
    if (starting) {
      fprintf(stderr,
              "camera-diag: out name=%s enabled=yes handler=%s pool=%s role=%s%s\n",
              name.UTF8String, handlerReady ? "yes" : "no", poolReady ? "yes" : "no",
              preview ? "preview" : still ? "still" : "other",
              (!handlerReady || !poolReady) ? " action=incomplete" : " action=use");
    }
    if (!handlerReady || !poolReady) {
      // Preview is the primary output. If it was requested but never received a
      // real PixelBufferHandler/BufferPool, fail loudly instead of starting a
      // stream that can only be black. StillImage is independent: a missing
      // still handler must not block a valid preview start.
      if (starting && preview) {
        fprintf(stderr,
                "camera-diag: start abort reason=incomplete_preview_output handler=%s pool=%s\n",
                handlerReady ? "yes" : "no", poolReady ? "yes" : "no");
        return nil;
      }
      continue;
    }
    *hasStill |= still;
    NSDictionary *output = @{@"BufferPool" : pool, @"PixelBufferHandler" : block,
                             @"StillImage" : @(still), @"Preview" : @(preview)};
    if (preview)
      [outputs insertObject:output atIndex:0];
    else
      [outputs addObject:output];
  }
  if (starting)
    fprintf(stderr, "camera-diag: start ready_outputs=%lu\n", (unsigned long)outputs.count);
  return outputs;
}

// Publish the exact still presentation timestamp before handing it to Fig.
static void publishLiveShotTimestamp(const char *captureId, size_t len, CMTime pts) {
  if (!liveShotValidID(captureId, len)) return;
  int64_t stamp = liveShotTimestamp(pts);
  if (!stamp) return;
  char backup[sizeof(IDROID_LIVE_SHOT_DIR) + 112];
  snprintf(backup, sizeof(backup), IDROID_LIVE_SHOT_DIR "/%s/still.jpg", captureId);
  if (access(backup, R_OK) != 0) return;
  char marker[sizeof(IDROID_LIVE_SHOT_DIR) + 32];
  snprintf(marker, sizeof(marker), IDROID_LIVE_SHOT_DIR "/pts-%lld", (long long)stamp);
  NSString *identifier = [[[NSString alloc] initWithBytes:captureId length:len
                                                 encoding:NSASCIIStringEncoding] autorelease];
  if ([identifier writeToFile:[NSString stringWithUTF8String:marker]
                   atomically:YES encoding:NSASCIIStringEncoding error:nil])
    fprintf(stderr, "camera-live bridge pts=%lld capture=%s\n", (long long)stamp, captureId);
}

/* R117-CAMERA-10.11: minimal StillImage ACK. Wire (little-endian):
   [tag=2][int32 captureIdLen][captureId UTF-8][int64 timestampNs][int32 status]
   [int32 byteCount][int64 guestTimestampMs][int32 errorCode]. */
static bool send_still_ack(int fd, const char *captureId, size_t captureIdLen,
                           int64_t timestampNs, int32_t status, uint32_t byteCount,
                           int32_t errorCode) {
  if (captureIdLen > 255) captureIdLen = 0;
  uint8_t packet[1 + 4 + 255 + 8 + 4 + 4 + 8 + 4];
  size_t n = 0;
  packet[n++] = 2;
  packet[n++] = (uint8_t)(captureIdLen & 0xFF);
  packet[n++] = (uint8_t)((captureIdLen >> 8) & 0xFF);
  packet[n++] = 0;
  packet[n++] = 0;
  if (captureIdLen) {
    memcpy(packet + n, captureId, captureIdLen);
    n += captureIdLen;
  }
  uint64_t ts = (uint64_t)timestampNs;
  for (int i = 0; i < 8; i++) packet[n++] = (uint8_t)(ts >> (8 * i));
  for (int i = 0; i < 4; i++) packet[n++] = (uint8_t)((uint32_t)status >> (8 * i));
  for (int i = 0; i < 4; i++) packet[n++] = (uint8_t)(byteCount >> (8 * i));
  uint64_t guestTs = (uint64_t)camera_diag_now_ms();
  for (int i = 0; i < 8; i++) packet[n++] = (uint8_t)(guestTs >> (8 * i));
  for (int i = 0; i < 4; i++) packet[n++] = (uint8_t)((uint32_t)errorCode >> (8 * i));
  ssize_t sent;
  do {
    sent = send(fd, packet, n, MSG_NOSIGNAL);
  } while (sent < 0 && errno == EINTR);
  if (sent != (ssize_t)n) {
    fprintf(stderr, "camera-diag: still-ack failed errno=%d sent=%zd len=%zu\n",
            errno, sent, n);
    return false;
  }
  fprintf(stderr, "camera-diag: still-ack captureId=%.*s status=%d bytes=%u guest_ts=%llu\n",
          (int)captureIdLen, captureIdLen ? captureId : "", status, byteCount,
          (unsigned long long)guestTs);
  return true;
}

static void pump(CFTypeRef stream, int fd, uint64_t session, CFStringRef port) {
  NSArray *outputs = nil;
  struct NV12Scratch scratch = {0};
  struct StreamState *state = CMBaseObjectGetDerivedStorage(stream);
  uint8_t *buf = NULL;
  int count = 0;
  bool active;
  pthread_mutex_lock(&state->lock);
  state->pumpThread = pthread_self();
  state->hasPumpThread = true;
  active = (state->session == session && state->control != 0);
  pthread_mutex_unlock(&state->lock);

  if (active) {
    const uint8_t enableMeta = CAMERA_CMD_ENABLE_SCENE_META;
    ssize_t en;
    do {
      en = send(fd, &enableMeta, 1, MSG_DONTWAIT);
    } while (en < 0 && errno == EINTR);
  }
  struct FrameSize sizes[2];
  bool handshake = active && read_all(fd, sizes, sizeof(sizes)) &&
                   supported_size(sizes[0]) && supported_size(sizes[1]);
  if (handshake) {
    fprintf(stderr, "camera-diag: pump handshake sizes=%ux%u still=%ux%u\n",
            sizes[0].width, sizes[0].height, sizes[1].width, sizes[1].height);
    size_t capacity = MAX((size_t)sizes[0].width * sizes[0].height,
                          (size_t)sizes[1].width * sizes[1].height);
    buf = malloc(8 + capacity * 3 / 2);
    int64_t first = 0;
    CMTime base = kCMTimeInvalid;
    // The viewfinder and recorder both retain buffers from this continuous output.
    // Bound the backlog without limiting individual still requests.
    NSDictionary *captureLimits = @{(id)kCVPixelBufferPoolAllocationThresholdKey : @6};
    // VT holds source buffers while MediaCodec starts and returns its parameter sets.
    // Allow up to 400 ms more at 30 fps, including the first replies after setup.
    NSDictionary *startupLimits = @{(id)kCVPixelBufferPoolAllocationThresholdKey : @18};
    int drainFrames = 0;
    while (buf && active) {
      uint8_t tag = 0;
      if (!read_all(fd, &tag, 1)) break;
      if (tag == CAMERA_FRAME_TAG_SCENE_META) {
        struct SceneMeta nextMeta;
        if (!read_all(fd, &nextMeta, sizeof(nextMeta))) break;
        if (isfinite(nextMeta.normalizedSnr) && isfinite(nextMeta.exposureTimeSec)) {
          pthread_mutex_lock(&state->lock);
          state->sceneMeta = nextMeta;
          pthread_mutex_unlock(&state->lock);
          fprintf(stderr, "camera-diag: scene-meta flags=%u lux=%d snr=%.2f exp=%.5f agc=%.1f\n",
                  nextMeta.flags, nextMeta.lux, nextMeta.normalizedSnr,
                  nextMeta.exposureTimeSec, (double)nextMeta.agc);
        }
        continue;
      }
      if (tag != 0 && tag != 1 && tag != 3) break;
      bool isStill = tag == 1 || tag == 3;
      int sizeIndex = isStill ? 1 : 0;
      int frameWidth = sizes[sizeIndex].width, frameHeight = sizes[sizeIndex].height;
      size_t payloadBytes = (size_t)frameWidth * frameHeight * 3 / 2;
      char captureId[256];
      size_t captureIdLen = 0;
      size_t receivedBytes = 8 + payloadBytes;
      if (!read_all(fd, buf, 8)) break;
      if (tag == 3) {
        uint8_t lenBytes[2];
        if (!read_all(fd, lenBytes, 2)) break;
        captureIdLen = (size_t)lenBytes[0] | ((size_t)lenBytes[1] << 8);
        if (captureIdLen > 255) break;
        if (captureIdLen && !read_all(fd, captureId, captureIdLen)) break;
        captureId[captureIdLen] = 0;
        receivedBytes = 8 + 2 + captureIdLen + payloadBytes;
      }
      if (!read_all(fd, buf + 8, payloadBytes)) break;
      bool stillEmitted = false;
      int32_t stillError = 0;
      int64_t ts = 0;
      memcpy(&ts, buf, sizeof(ts));
      @autoreleasepool {
        NSArray *previous = nil;
        pthread_mutex_lock(&state->lock);
        active = (state->session == session && state->control != 0);
        if (active && (!outputs || state->outputsChanged)) {
          previous = outputs;
          outputs = [stream_outputs(state->properties, &state->hasStillOutput, false) retain];
          state->outputsChanged = false;
        }
        pthread_mutex_unlock(&state->lock);
        [previous release];
        if (!active) break;
        if (!first) {
          first = ts;
          base = CMClockGetTime(CMClockGetHostTimeClock());
        }
        CMTime pts = CMTimeAdd(base, CMTimeMake(ts - first, 1000000000));
        NSDictionary *limits = captureLimits;
        if (!isStill) {
          if (cameraEncoderStarting()) {
            drainFrames = 3;
            limits = startupLimits;
          } else if (drainFrames) {
            --drainFrames;
            limits = startupLimits;
          }
        }
        for (NSDictionary *output in outputs) {
          BOOL still = [output[@"StillImage"] boolValue];
          if (still != isStill)
            continue;
          CVPixelBufferPoolRef pool = (CVPixelBufferPoolRef)output[@"BufferPool"];
          FrameHandler emit = output[@"PixelBufferHandler"];
          CVPixelBufferRef pixel = NULL;
          if (CVPixelBufferPoolCreatePixelBufferWithAuxAttributes(
                  NULL, pool, still ? NULL : (CFDictionaryRef)limits, &pixel))
            continue;  // a busy pool must not starve the other consumers
          OSType format = CVPixelBufferGetPixelFormatType(pixel);
          uint16_t cropW = frameWidth, cropH = frameHeight;
          bool nv12 = format == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange ||
                      format == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange;
          bool filled = nv12 ? fill_nv12(pixel, buf + 8, frameWidth, frameHeight, &cropW, &cropH)
                             : !still && format == kCVPixelFormatType_32BGRA &&
                                   fill_bgra(pixel, buf + 8, frameWidth, frameHeight, &scratch, &cropW, &cropH);
          if (!filled) {
            CVPixelBufferRelease(pixel);
            continue;
          }
          if ([output[@"Preview"] boolValue]) {
            pthread_mutex_lock(&state->lock);
            if (state->session == session) preview_crop(state, cropW, cropH);
            pthread_mutex_unlock(&state->lock);
          }
          if (nv12)
            CVBufferSetAttachment(pixel, kCVImageBufferYCbCrMatrixKey,
                                  kCVImageBufferYCbCrMatrix_ITU_R_601_4,
                                  kCVAttachmentMode_ShouldPropagate);
          CVBufferSetAttachment(pixel, CFSTR("MetadataDictionary"),
                                (CFTypeRef) @{@"PortType" : (NSString *)port},
                                kCVAttachmentMode_ShouldPropagate);
          if (still && !stillEmitted) publishLiveShotTimestamp(captureId, captureIdLen, pts);
          emit(pixel, pts);
          if (still) stillEmitted = true;
          if (output == outputs.firstObject)
            count++;
          CVPixelBufferRelease(pixel);
          // A handler can stop its own stream without waiting for the pump.
          if (output != outputs.lastObject) {
            pthread_mutex_lock(&state->lock);
            active = state->session == session && state->control != 0;
            pthread_mutex_unlock(&state->lock);
            if (!active) break;
          }
        }
      }
      if (isStill) {
        if (!stillEmitted) stillError = 0x5354494c; /* 'STIL': no StillImage output accepted */
        send_still_ack(fd, captureId, captureIdLen, ts, stillEmitted ? 0 : 1,
                       (uint32_t)receivedBytes, stillError);
      }
    }
  } else {
    fprintf(stderr, "camera-diag: pump handshake fail active=%s\n", active ? "yes" : "no");
  }
  [outputs release];
  fprintf(stderr, "camera-diag: pump exit frames=%d\n", count);
  free(scratch.bytes);
  free(buf);
  close(fd);
  int staleControl = -1;
  pthread_mutex_lock(&state->lock);
  if (state->session == session) {
    if (state->control) {
      staleControl = state->control - 1;
      state->control = 0;
    }
    state->hasStillOutput = false;
  }
  state->hasPumpThread = false;
  state->pumping = false;
  pthread_cond_broadcast(&state->done);
  pthread_mutex_unlock(&state->lock);
  if (staleControl >= 0) close(staleControl);
  fprintf(stderr, "camera-provider stopped after %d frames\n", count);
  CFRelease(stream);
}
static int start_stream(CFTypeRef stream) {
  struct StreamState *state = CMBaseObjectGetDerivedStorage(stream);
  pthread_mutex_lock(&state->lock);
  fprintf(stderr, "camera-diag: start enter stream=%p device=%s thread=0x%llx\n",
          stream, state->device ? state->device : "(null)", camera_diag_thread_id());
  if (state->control) {
    fprintf(stderr, "camera-diag: start exit status=0 reason=already_running\n");
    pthread_mutex_unlock(&state->lock);
    return 0;
  }
  if (state->pumping && state->hasPumpThread &&
      pthread_equal(pthread_self(), state->pumpThread)) {
    fprintf(stderr, "camera-diag: start exit status=-12780 reason=pump_thread\n");
    pthread_mutex_unlock(&state->lock);
    return -12780;
  }
  while (state->pumping)
    pthread_cond_wait(&state->done, &state->lock);
  if (state->control) {
    fprintf(stderr, "camera-diag: start exit status=0 reason=already_running_after_wait\n");
    pthread_mutex_unlock(&state->lock);
    return 0;
  }
  NSDictionary *handlers = state->properties[@"VideoOutputHandlers"];
  NSUInteger handlerCount = [handlers isKindOfClass:[NSDictionary class]] ? handlers.count : 0;
  BOOL pixelHandler = NO;
  if ([handlers isKindOfClass:[NSDictionary class]]) {
    for (id key in handlers) {
      id handler = handlers[key];
      id block = [handler isKindOfClass:[NSDictionary class]] ? handler[@"PixelBufferHandler"] : nil;
      if (block && block != [NSNull null]) {
        pixelHandler = YES;
        break;
      }
    }
  }
  bool hasStillOutput;
  NSArray *outputs = stream_outputs(state->properties, &hasStillOutput, true);
  NSUInteger outputCount = outputs.count;
  fprintf(stderr, "camera-diag: start outputs=%lu handlers=%lu pixel_handler=%s still=%s\n",
          (unsigned long)outputCount, (unsigned long)handlerCount,
          pixelHandler ? "yes" : "no", hasStillOutput ? "yes" : "no");
  if (!outputCount) {
    fprintf(stderr, "camera-diag: start exit status=-12780 reason=no_outputs\n");
    pthread_mutex_unlock(&state->lock);
    return -12780;
  }
  CFStringRef port = state->port;
  const char *device = state->device;
  uint64_t expectedSession = state->session;
  pthread_mutex_unlock(&state->lock);

  errno = 0;
  int fd = open(device, O_RDWR | O_CLOEXEC);
  int openErrno = errno;
  fprintf(stderr, "camera-diag: start open path=%s fd=%d errno=%d\n",
          device ? device : "(null)", fd, openErrno);
  if (fd < 0) {
    perror("camera-provider open");
    fprintf(stderr, "camera-diag: start exit status=-12780 reason=open_failed errno=%d\n", openErrno);
    return -12780;
  }
  errno = 0;
  int control = fcntl(fd, F_DUPFD_CLOEXEC, 0);
  int fcntlErrno = errno;
  if (control < 0) {
    close(fd);
    fprintf(stderr, "camera-diag: start exit status=-12780 reason=fcntl_failed errno=%d\n", fcntlErrno);
    return -12780;
  }
  fprintf(stderr, "camera-diag: start control fd=%d state=ok\n", control);

  pthread_mutex_lock(&state->lock);
  if (state->control || state->session != expectedSession) {
    int alreadyRunning = state->control != 0;
    pthread_mutex_unlock(&state->lock);
    close(control);
    close(fd);
    fprintf(stderr, "camera-diag: start exit status=%d reason=session_changed already_running=%s\n",
            alreadyRunning ? 0 : -12780, alreadyRunning ? "yes" : "no");
    return alreadyRunning ? 0 : -12780;
  }
  while (state->pumping)
    pthread_cond_wait(&state->done, &state->lock);
  if (state->control || state->session != expectedSession) {
    int alreadyRunning = state->control != 0;
    pthread_mutex_unlock(&state->lock);
    close(control);
    close(fd);
    fprintf(stderr, "camera-diag: start exit status=%d reason=session_changed_after_wait already_running=%s\n",
            alreadyRunning ? 0 : -12780, alreadyRunning ? "yes" : "no");
    return alreadyRunning ? 0 : -12780;
  }
  uint64_t session = ++state->session;
  state->hasStillOutput = hasStillOutput;
  start_controls(state, control);
  state->pumping = true;
  state->hasPumpThread = false;
  CFRetain(stream);
  fprintf(stderr, "camera-diag: start exit status=0 session=%llu control=%d\n",
          (unsigned long long)session, control);
  pthread_mutex_unlock(&state->lock);
  dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0),
                 ^{
                   pump(stream, fd, session, port);
                 });
  return 0;
}
static void stream_dispose(CFTypeRef o) {
  stop_stream(o);
  struct StreamState *state = CMBaseObjectGetDerivedStorage(o);
  [state->properties release];
  state->properties = nil;
  if (state->port) CFRelease(state->port);
  if (state->unique) CFRelease(state->unique);
  state->port = state->unique = NULL;
  if (state->lockInit) {
    pthread_cond_destroy(&state->done);
    pthread_mutex_destroy(&state->lock);
    state->lockInit = false;
  }
}
static int stop(CFTypeRef o) {
  (void)o;
  return 0;
}
struct StreamMethods {
  uintptr_t version;
  int (*start)(CFTypeRef);
  int (*stop)(CFTypeRef);
  void *reserved[21];
};
static const struct StreamMethods stream_methods = {
    1, start_stream, stop_stream, {0}};
static const uintptr_t device_methods[24] = {1};
static const struct Base stream_base = {.version = 1,
                                        .storage = sizeof(struct StreamState),
                                        .copy = stream_copy,
                                        .finalize = stream_dispose,
                                        .set = set,
                                        .invalidate = stop_stream};
static const struct Table stream_table = {NULL, &stream_base, &stream_methods};
static int device_copy(CFTypeRef o, CFStringRef k, CFAllocatorRef a,
                       CFTypeRef *out) {
  (void)a;
  *out = NULL;
  if (CFEqual(k, CFSTR("SupportedPropertiesDictionary")))
    *out = CFRetain((CFTypeRef) @{
      @"StreamArray" : [NSDictionary dictionary],
      @"Clock" : [NSDictionary dictionary]
    });
  else if (CFEqual(k, CFSTR("Clock")))
    *out = CFRetain(CMClockGetHostTimeClock());
  else if (CFEqual(k, CFSTR("StreamArray")))
    *out = CFRetain(*(CFArrayRef *)CMBaseObjectGetDerivedStorage(o));
  if (!*out) {
    static int unknownDevLogs;
    if (++unknownDevLogs <= 120)
      fprintf(stderr, "camera-diag: device-copy missing key=%s\n", [(NSString *)k UTF8String]);
  }
  return *out ? 0 : -12784;
}
static void dispose(CFTypeRef dev) {
  CFArrayRef arr = *(CFArrayRef *)CMBaseObjectGetDerivedStorage(dev);
  if (arr)
    CFRelease(arr);
}
static const struct Base dev_base = {.version = 1,
                                     .storage = sizeof(CFArrayRef),
                                     .copy = device_copy,
                                     .invalidate = stop,
                                     .finalize = dispose};
static const struct Table dev_table = {NULL, &dev_base, device_methods};
int ISPCaptureDeviceCreate(CFAllocatorRef alloc, CFTypeRef deviceID,
                           CFTypeRef *out) {
  unsigned long long callId =
      __atomic_add_fetch(&cameraDiagCreateCount, 1ULL, __ATOMIC_RELAXED);
  fprintf(stderr,
          "camera-diag: ISPCreate enter id=%llu out=%s deviceID=%s thread=0x%llx time_ms=%llu\n",
          callId, out ? "yes" : "no", deviceID ? "yes" : "no",
          camera_diag_thread_id(), camera_diag_now_ms());
  fprintf(stderr, "camera-diag: provider entry=ISPCaptureDeviceCreate preload=%s\n",
          cameraDiagPreloaded ? "yes" : "no");
  const char *profilePathC = idroidCameraProfilePath();
  NSString *profilePath = [NSString stringWithUTF8String:profilePathC];
  BOOL profileExists = [[NSFileManager defaultManager] fileExistsAtPath:profilePath];
  fprintf(stderr, "camera-diag: profile path=%s exists=%s\n",
          profilePathC, profileExists ? "yes" : "no");
  NSDictionary *profile = [NSDictionary dictionaryWithContentsOfFile:profilePath];
  NSArray *devices = [profile isKindOfClass:[NSDictionary class]]
                         ? profile[@"AVCaptureDevices"]
                         : nil;
  if (![devices isKindOfClass:[NSArray class]]) devices = nil;
  if (profile)
    fprintf(stderr, "camera-diag: profile parsed=yes devices=%lu\n",
            (unsigned long)devices.count);
  else
    fprintf(stderr, "camera-diag: profile parsed=no devices=0\n");
  (void)deviceID;
  NSMutableArray *streams = [NSMutableArray array];
  NSUInteger deviceIndex = 0;
  for (NSDictionary *device in devices) {
    if (![device isKindOfClass:[NSDictionary class]]) {
      fprintf(stderr, "camera-diag: device index=%lu skip=not_dict\n",
              (unsigned long)deviceIndex);
      deviceIndex++;
      continue;
    }
    NSString *name = device[@"uniqueName"];
    if (![name isKindOfClass:[NSString class]]) {
      fprintf(stderr, "camera-diag: device index=%lu skip=no_name\n",
              (unsigned long)deviceIndex);
      deviceIndex++;
      continue;
    }
    // fwprep names each prepared device's stream; a profile prepared before it did, by name.
    int kind = [device[@"iDroidStream"] intValue];
    if (!kind && [name isEqualToString:@"Front Camera"]) kind = 7;
    if (!kind && [name isEqualToString:@"Back Camera"]) kind = 5;
    const char *path = kind == 5 ? "/dev/idroid-camera-stream"
                     : kind == 6 ? "/dev/idroid-camera-ultrawide-stream"
                     : kind == 7 ? "/dev/idroid-camera-front-stream" : NULL;
    if (!path) {
      fprintf(stderr, "camera-diag: device index=%lu name=%s kind=%d skip=no_node\n",
              (unsigned long)deviceIndex, name.UTF8String, kind);
      deviceIndex++;
      continue;
    }
    BOOL front = kind == 7;
    NSString *port = device[@"iDroidPortType"];
    if (![port isKindOfClass:[NSString class]])
      port = front ? @"PortTypeFront" : kind == 6 ? @"PortTypeBackSuperWide" : @"PortTypeBack";
    NSDictionary *formats = device[@"MultiStream"][@"FigCaptureStreamFormats"];
    if (![formats isKindOfClass:[NSDictionary class]]) formats = nil;
    NSUInteger formatCount = formats.count;
    // Prepared profiles have one physical stream format per wide-angle lens.
    NSDictionary *format = formatCount == 1 ? [formats allValues].firstObject : nil;
    if (!format) {
      fprintf(stderr,
              "camera-diag: device index=%lu name=%s kind=%d skip=formats count=%lu\n",
              (unsigned long)deviceIndex, name.UTF8String, kind,
              (unsigned long)formatCount);
      deviceIndex++;
      continue;
    }
    fprintf(stderr,
            "camera-diag: device index=%lu name=%s kind=%d port=%s node=%s formats=%lu\n",
            (unsigned long)deviceIndex, name.UTF8String, kind, port.UTF8String,
            path, (unsigned long)formatCount);
    CFTypeRef stream = NULL;
    int err = CMDerivedObjectCreate(alloc, &stream_table, FigCaptureStreamGetClassID(), &stream);
    if (err) {
      fprintf(stderr,
              "camera-diag: CMDerivedObjectCreate stream fail index=%lu err=%d\n",
              (unsigned long)deviceIndex, err);
      return camera_diag_create_exit(err);
    }
    fprintf(stderr,
            "camera-diag: CMDerivedObjectCreate stream ok index=%lu err=0\n",
            (unsigned long)deviceIndex);
    struct StreamState *state = CMBaseObjectGetDerivedStorage(stream);
    pthread_mutex_init(&state->lock, NULL);
    pthread_cond_init(&state->done, NULL);
    state->lockInit = true;
    state->width = [format[@"SensorWidth"] intValue];
    state->height = [format[@"SensorHeight"] intValue];
    state->front = front;
    state->device = path;
    state->port = CFRetain((CFStringRef)port);
    state->unique = CFRetain((CFStringRef)name);
    state->sceneMeta = (struct SceneMeta){
        SCENE_META_AE_STABLE, 400, 32.0f, 1.0f / 100.0f, 256};
    state->properties = [device[@"iDroidLensProperties"] mutableCopy];
    [streams addObject:(id)stream];
    CFRelease(stream);
    fprintf(stderr, "camera-diag: stream port=%d node=%s unique=%s\n",
            kind, path, name.UTF8String);
    deviceIndex++;
  }
  fprintf(stderr, "camera-diag: streams count=%lu\n", (unsigned long)streams.count);
  if (!streams.count) {
    fprintf(stderr, "camera-diag: provider error stage=streams reason=no_streams\n");
    fprintf(stderr, "camera-diag: provider create result=fail err=-12780\n");
    return camera_diag_create_exit(-12780);
  }
  int err = CMDerivedObjectCreate(alloc, &dev_table, FigCaptureDeviceGetClassID(), out);
  fprintf(stderr, "camera-diag: CMDerivedObjectCreate device %s err=%d\n",
          err ? "fail" : "ok", err);
  if (err)
    fprintf(stderr, "camera-diag: provider error stage=CMDerivedObjectCreate err=%d\n", err);
  else
    *(CFArrayRef *)CMBaseObjectGetDerivedStorage(*out) = CFArrayCreateCopy(alloc, (CFArrayRef)streams);
  fprintf(stderr, "camera-provider create %d\n", err);
  fprintf(stderr, "camera-diag: provider create result=%s err=%d\n", err ? "fail" : "ok", err);
  return camera_diag_create_exit(err);
}

/* D93's dyld shared cache already contains a real /System/Library/MediaCapture/H16ISP.mediacapture.
   CMCapture dlopen()s that path before dlsym()ing H16ISPCaptureDeviceCreate, so the cache image
   shadows the provider prepared in the guest root and tries to boot real ISP hardware through
   AppleH16CamIn. Redirect that one dlopen to this preloaded provider. */
typedef void *(*idroid_dlopen_from_fn)(const char *, int, void *);
static void *idroid_dlopen(const char *path, int mode) {
  static idroid_dlopen_from_fn real;
  /* dlsym(..., "dlopen") would resolve back to this interposed function and recurse;
     dlopen_from is the un-interposed entry point exported by libdyld. */
  if (!real) real = (idroid_dlopen_from_fn)dlsym(RTLD_DEFAULT, "dlopen_from");
  void *caller = (void *)__builtin_return_address(0);
  if (path && strstr(path, "H16ISP.mediacapture")) {
    fprintf(stderr, "camera-diag: redirect dlopen %s -> /usr/libexec/idroid-h13isp.dylib real=%p\n", path, (void *)real);
    if (real) {
      void *h = real("/usr/libexec/idroid-h13isp.dylib", mode, caller);
      if (h) return h;
    }
  }
  return real ? real(path, mode, caller) : NULL;
}
__attribute__((used, section("__DATA,__interpose"))) static const struct {
  const void *replacement;
  const void *replacee;
} idroidDlopenInterpose = {(const void *)&idroid_dlopen, (const void *)&dlopen};

/* 22G100 CMCapture's _sCameraDriverInfo[AppleH13CamIn] dlsym()s this exact name from
   /System/Library/MediaCapture/H13ISP.mediacapture. Keep ISPCaptureDeviceCreate above
   as the original entry and forward with the same (allocator, deviceID, out) ABI. */
int H13ISPCaptureDeviceCreate(CFAllocatorRef alloc, CFTypeRef deviceID,
                              CFTypeRef *out) {
  return ISPCaptureDeviceCreate(alloc, deviceID, out);
}
/* D93/H16 CMCapture's AppleH16CamIn driver looks up this symbol from H16ISP.mediacapture. */
int H16ISPCaptureDeviceCreate(CFAllocatorRef alloc, CFTypeRef deviceID,
                              CFTypeRef *out) {
  return ISPCaptureDeviceCreate(alloc, deviceID, out);
}
__attribute__((constructor)) static void registerCameraEncoder(void) {
  cameraDiagPreloaded = 1;
  const char *inject = getenv("DYLD_INSERT_LIBRARIES");
  Dl_info info;
  const char *self = "-";
  if (dladdr((void *)&registerCameraEncoder, &info) && info.dli_fname)
    self = info.dli_fname;
  fprintf(stderr, "camera-diag: preload enter pid=%d inject=%s\n",
          getpid(), inject ? inject : "-");
  registerVideoEncoder(kCMVideoCodecType_H264, nil);
  fprintf(stderr, "camera-diag: preload result=ok self=%s encoder=h264\n", self);
}
