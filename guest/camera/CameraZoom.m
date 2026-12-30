// SPDX-License-Identifier: GPL-3.0-or-later
#import <Foundation/Foundation.h>
#import "LiveShot.h"
#import <objc/runtime.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#import <objc/message.h>
#include <poll.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>
#include <dlfcn.h>

#define CAMERA_ZOOM_DEVICE "/dev/idroid-camera-absolute-zoom"

// fwprep publishes separate Camera2 streams. A physical wide stream already
// starts at 1x, even when a separate ultra wide stream is available.
static BOOL separateWideStream(NSArray *devices) {
  BOOL wide = NO;
  for (NSDictionary *device in devices) {
    if ([device[@"uniqueName"] isEqual:@"Back Dual Wide Camera"]) return NO;
    if ([device[@"uniqueName"] isEqual:@"Back Camera"] && [device[@"iDroidStream"] isEqual:@5])
      wide = YES;
  }
  return wide;
}

// CameraUI on D27 (24B156), observed in Camera on device. Position 0 is
// the rear camera. At graph rebuild Camera applies this multiplier again
// to the previous zoom, e.g. 1.05687 -> 2.11375, then clamps at 3x.
static double (*originalFactor)(id, SEL, NSInteger);
static double wideFactor(id self, SEL cmd, NSInteger position) {
  double factor = originalFactor(self, cmd, position);
  return position == 0 && factor == 2.0 ? 1.0 : factor;
}

static void cameraZoomLog(const char *format, ...) __attribute__((format(printf, 1, 2)));
static double probeWideFactor(id self, SEL cmd, NSInteger position) {
  double factor = originalFactor(self, cmd, position);
  cameraZoomLog("superWideToWide position=%ld raw=%.3f", (long)position, factor);
  return factor;
}

static void cameraZoomLog(const char *format, ...) __attribute__((format(printf, 1, 2)));
static void cameraZoomLog(const char *format, ...) {
  char message[512];
  va_list args;
  va_start(args, format);
  vsnprintf(message, sizeof message, format, args);
  va_end(args);
  fprintf(stderr, "idroid-camera-zoom: %s\n", message);
  fflush(stderr);
}

// 22G100 CAMCaptureCapabilities uses this getter for the single rear camera's
// photo mode. Leave Apple's video, front, portrait and composite-camera caps alone.
static double (*originalBackPhotoZoomMax)(id, SEL);
static double camera2PhotoZoomMax;

static double nativePhotoZoomLimit(double original, double hostMaximum) {
  if (!isfinite(original) || original <= 1.0 || !isfinite(hostMaximum) || hostMaximum < 5.0)
    return original;
  // Hardware supplies up to hostMaximum. Only the remainder uses the original
  // Guest crop budget, which is still limited by the capture device.
  return fmax(original, fmin(25.0, hostMaximum * original));
}

static double backPhotoZoomMax(id self, SEL cmd) {
  return nativePhotoZoomLimit(originalBackPhotoZoomMax(self, cmd), camera2PhotoZoomMax);
}

static void installBackPhotoZoomLimit(Class capabilities, NSArray *devices) {
  for (NSDictionary *device in devices) {
    if (![device[@"uniqueName"] isEqual:@"Back Camera"] || ![device[@"iDroidStream"] isEqual:@5])
      continue;
    NSNumber *reported = device[@"iDroidCamera2ZoomMax"];
    if (![reported isKindOfClass:[NSNumber class]]) return;
    double maximum = reported.doubleValue;
    if (!isfinite(maximum) || maximum < 5.0) return;
    Method method = class_getInstanceMethod(capabilities, NSSelectorFromString(@"_backPhotoModeMaximumZoomFactor"));
    if (!method || strcmp(method_getTypeEncoding(method), "d16@0:8")) return;
    camera2PhotoZoomMax = maximum;
    originalBackPhotoZoomMax = (void *)method_setImplementation(method, (IMP)backPhotoZoomMax);
    return;
  }
}

static void splitZoomFactor(double requested, double hostMinZoom, double hostMaxZoom,
                            double *outHardware, double *outDigital) {
  if (!isfinite(requested) || requested <= 0.0) requested = 1.0;
  double hw = fmax(hostMinZoom, fmin(hostMaxZoom, requested));
  *outHardware = hw;
  // A wider request saturates at the physical lens. Only over-range magnification
  // can use digital crop, so no software path pretends to supply a wider lens.
  *outDigital = fmax(1.0, requested / hw);
}

// AVFoundation reports UI zoom separately from videoZoomFactor. When the device
// publishes displayVideoZoomFactorMultiplier, carry it into the Host's absolute
// CONTROL_ZOOM_RATIO. Do not guess a multiplier from an earlier probe result:
// that leaked one device's optical ratio into unrelated devices and sessions.
static double zoomDisplayMultiplier(id self) {
  SEL sel = NSSelectorFromString(@"displayVideoZoomFactorMultiplier");
  if (self && [self respondsToSelector:sel]) {
    double m = ((double (*)(id, SEL))objc_msgSend)(self, sel);
    if (isfinite(m) && m > 0.0 && fabs(m - 1.0) > 0.001) return m;
  }
  return 1.0;
}

// AVFoundation rampToVideoZoomFactor:withRate: defines rate in powers of two per second.
static double rampDurationForRate(double fromFactor, double toFactor, double rate) {
  if (isnan(fromFactor) || isnan(toFactor) || isnan(rate) ||
      isinf(fromFactor) || isinf(toFactor) || isinf(rate) ||
      fromFactor <= 0.0 || toFactor <= 0.0 || rate <= 0.0)
    return 0.0;
  double delta = fabs(log2(toFactor / fromFactor));
  return delta < 1e-4 ? 0.0 : delta / rate;
}

static double rampFactorAt(double fromFactor, double toFactor, double progress) {
  if (progress <= 0.0) return fromFactor;
  if (progress >= 1.0) return toFactor;
  if (fromFactor <= 0.0 || toFactor <= 0.0) return toFactor;
  return fromFactor * pow(toFactor / fromFactor, progress);
}

static uint64_t zoomNowNs(void) {
  struct timespec ts;
  if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
  return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

typedef enum {
  ZoomSendUnsupported = 0,
  ZoomSendOk = 1,
  ZoomSendBusy = 2,
  ZoomSendStale = 3,
} ZoomSendResult;

static int defaultOpenZoomDevice(void) {
  return open(CAMERA_ZOOM_DEVICE, O_RDWR | O_CLOEXEC | O_NONBLOCK);
}

static pthread_mutex_t zoomLock = PTHREAD_MUTEX_INITIALIZER;
static int (*zoomOpenDevice)(void) = defaultOpenZoomDevice;
static int zoomFd = -1;
static double hostMinZoom = 1.0;
static double hostMaxZoom = 1.0;
static uint64_t zoomConnGen = 0;
static BOOL hooksInstalled = NO;
static char hardwareZoomKey;
static SEL selPosition;
static SEL selGetZoom;
static SEL selSetZoom;
static SEL selCancelRamp;
static SEL selLockForConfig;
static SEL selUnlockForConfig;
static double (*origGetVideoZoomFactor)(id, SEL);
static void (*origSetVideoZoomFactor)(id, SEL, double);
static void (*origRampToVideoZoomFactor)(id, SEL, double, float);
static void (*origRampToVideoZoomFactorRateD)(id, SEL, double, double);
static void (*origRampToVideoZoomFactorTuningF)(id, SEL, float, NSInteger);
static void (*origRampExpToVideoZoomFactorF)(id, SEL, float, double);
static void (*origCancelVideoZoomRamp)(id, SEL);
static BOOL (*origIsRampingVideoZoom)(id, SEL);

static pthread_mutex_t rampLock = PTHREAD_MUTEX_INITIALIZER;
static dispatch_queue_t rampQueue = NULL;
static dispatch_source_t activeRampTimer = NULL;
static id activeRampDevice = nil;
static id rampingKvoDevice = nil;
static uint64_t activeRampGen = 0;
static uint64_t activeRampConnGen = 0;
static uint64_t nextRampGen = 0;
static uint64_t activeOpGen = 0;
static double activeRampFrom = 1.0;
static double activeRampTo = 1.0;
static double activeRampDuration = 0.0;
static uint64_t activeRampStartNs = 0;
static int activeRampTailRetries = 0;

static dispatch_queue_t getRampQueue(void) {
  static dispatch_once_t once;
  dispatch_once(&once, ^{
    rampQueue = dispatch_queue_create("dev.idroid.camera.ramp", DISPATCH_QUEUE_SERIAL);
  });
  return rampQueue;
}

static BOOL readHandshakeFloat(int fd, float *out) {
  uint8_t buf[4];
  size_t got = 0;
  uint64_t deadline = zoomNowNs() + 50000000ULL;
  while (got < sizeof(buf)) {
    uint64_t now = zoomNowNs();
    if (now >= deadline) return NO;
    int waitMs = (int)((deadline - now + 999999ULL) / 1000000ULL);
    struct pollfd pfd = {fd, POLLIN, 0};
    int pr;
    do {
      pr = poll(&pfd, 1, waitMs);
    } while (pr < 0 && errno == EINTR);
    if (pr <= 0 || !(pfd.revents & POLLIN)) return NO;
    ssize_t n;
    do {
      n = recv(fd, buf + got, sizeof(buf) - got, MSG_DONTWAIT);
    } while (n < 0 && errno == EINTR);
    if (n <= 0) {
      if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) continue;
      return NO;
    }
    got += (size_t)n;
  }
  memcpy(out, buf, sizeof(*out));
  return YES;
}

static BOOL ensureZoomConnectionLocked(BOOL allowReconnect, uint64_t expectedConnGen,
                                       double *outMaxZoom, uint64_t *outConnGen) {
  if (zoomFd >= 0) {
    // Detect host-initiated disconnect (e.g. rear source/baseline switch or link reset)
    // before reusing the cached zoom limit.
    struct pollfd pfd = {zoomFd, POLLIN, 0};
    if (poll(&pfd, 1, 0) > 0 && (pfd.revents & (POLLHUP | POLLERR | POLLNVAL | POLLIN))) {
      char probe;
      ssize_t pn = recv(zoomFd, &probe, 1, MSG_PEEK | MSG_DONTWAIT);
      if (pn == 0 || (pn < 0 && errno != EAGAIN && errno != EWOULDBLOCK) ||
          (pfd.revents & (POLLHUP | POLLERR | POLLNVAL))) {
        close(zoomFd);
        zoomFd = -1;
        hostMaxZoom = 1.0;
      }
    }
  }
  if (expectedConnGen != 0 && (zoomFd < 0 || zoomConnGen != expectedConnGen)) {
    return NO;
  }
  if (zoomFd < 0) {
    if (!allowReconnect) return NO;
    int fd = zoomOpenDevice();
    if (fd < 0) return NO;
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
    float minZoom = 1.0f, maxZoom = 1.0f;
    if (!readHandshakeFloat(fd, &minZoom) || !readHandshakeFloat(fd, &maxZoom) ||
        !isfinite(minZoom) || !isfinite(maxZoom) || minZoom <= 0.0f || maxZoom < minZoom) {
      close(fd);
      return NO;
    }
    zoomFd = fd;
    hostMinZoom = minZoom;
    hostMaxZoom = maxZoom;
    zoomConnGen++;
    cameraZoomLog("camera-zoom handshake host_range=%.3f..%.3f gen=%llu",
                  hostMinZoom, hostMaxZoom, (unsigned long long)zoomConnGen);
  }
  if (outMaxZoom) *outMaxZoom = hostMaxZoom;
  if (outConnGen) *outConnGen = zoomConnGen;
  return hostMaxZoom > 1.001 || hostMinZoom < 0.999;
}

static BOOL hostSupportsHardwareZoom(BOOL allowReconnect, uint64_t expectedConnGen,
                                     uint64_t *outConnGen) {
  pthread_mutex_lock(&zoomLock);
  BOOL ok = ensureZoomConnectionLocked(allowReconnect, expectedConnGen, NULL, outConnGen);
  pthread_mutex_unlock(&zoomLock);
  return ok;
}

static void clearHardwareZoom(id self) {
  pthread_mutex_lock(&rampLock);
  objc_setAssociatedObject(self, &hardwareZoomKey, nil, OBJC_ASSOCIATION_COPY);
  pthread_mutex_unlock(&rampLock);
}

static BOOL readHardwareZoom(id self, double *outZoom) {
  pthread_mutex_lock(&rampLock);
  NSNumber *n = objc_getAssociatedObject(self, &hardwareZoomKey);
  BOOL has = (n != nil);
  double value = has ? [n doubleValue] : 1.0;
  pthread_mutex_unlock(&rampLock);
  if (has && outZoom) *outZoom = value;
  return has;
}

static BOOL isZoomOpValidLocked(uint64_t expectedRampGen, uint64_t expectedOpGen) {
  if (expectedRampGen != 0 && activeRampGen != expectedRampGen) return NO;
  if (expectedOpGen != 0 && activeOpGen != expectedOpGen) return NO;
  return YES;
}

// Ensure connection under zoomLock (without holding rampLock across poll), then
// atomically verify ramp/operation generation, execute the nonblocking send, and commit
// the associated zoom factor under zoomLock -> rampLock so cancellation and newer setters
// stay strictly ordered.
static ZoomSendResult commitHardwareZoom(id self, double requested, double *outDigital,
                                         uint64_t expectedRampGen, uint64_t expectedOpGen,
                                         uint64_t expectedConnGen, uint64_t *outConnGen) {
  if (isnan(requested) || isinf(requested) || requested <= 0.0) return ZoomSendUnsupported;
  double multiplier = zoomDisplayMultiplier(self);
  double displayRequested = requested * multiplier;
  if (!isfinite(displayRequested)) return ZoomSendUnsupported;
  pthread_mutex_lock(&zoomLock);
  ZoomSendResult result = ZoomSendUnsupported;
  double digital = 1.0;
  uint64_t connGen = 0;
  BOOL allowReconnect = (expectedConnGen == 0);
  int maxAttempts = allowReconnect ? 2 : 1;
  for (int attempt = 0; attempt < maxAttempts && result == ZoomSendUnsupported; ++attempt) {
    double maxZoom = 1.0;
    if (!ensureZoomConnectionLocked(allowReconnect, expectedConnGen, &maxZoom, &connGen)) break;
    double hwZoom = 1.0;
    splitZoomFactor(displayRequested, hostMinZoom, maxZoom, &hwZoom, &digital);
    float value = (float)hwZoom;
    uint8_t pkt[5];
    pkt[0] = 1;
    memcpy(pkt + 1, &value, sizeof(value));

    pthread_mutex_lock(&rampLock);
    if (!isZoomOpValidLocked(expectedRampGen, expectedOpGen)) {
      result = ZoomSendStale;
      pthread_mutex_unlock(&rampLock);
      break;
    }
    ssize_t n;
    do {
      n = send(zoomFd, pkt, sizeof(pkt), MSG_DONTWAIT);
    } while (n < 0 && errno == EINTR);
    if (n == (ssize_t)sizeof(pkt)) {
      if (self) objc_setAssociatedObject(self, &hardwareZoomKey, @(requested), OBJC_ASSOCIATION_COPY);
      result = ZoomSendOk;
      pthread_mutex_unlock(&rampLock);
      cameraZoomLog("camera-zoom forward internal=%.3f multiplier=%.3f display=%.3f hw=%.3f digital=%.3f",
                    requested, multiplier, displayRequested, hwZoom, digital);
    } else if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
      // Do not treat a full socket buffer as successful delivery.
      result = ZoomSendBusy;
      pthread_mutex_unlock(&rampLock);
      break;
    } else {
      pthread_mutex_unlock(&rampLock);
      close(zoomFd);
      zoomFd = -1;
      hostMaxZoom = 1.0;
      if (!allowReconnect) break;
    }
  }
  pthread_mutex_unlock(&zoomLock);
  if (result == ZoomSendOk) {
    if (outDigital) *outDigital = digital;
    if (outConnGen) *outConnGen = connGen;
  }
  return result;
}

static BOOL isRearDevice(id self) {
  if (!self || !selPosition) return NO;
  NSInteger pos = ((NSInteger (*)(id, SEL))objc_msgSend)(self, selPosition);
  return pos == 1;  // AVCaptureDevicePositionBack
}

static void setDigitalCrop(id self, double digital, BOOL alreadyLocked,
                           uint64_t expectedRampGen, uint64_t expectedOpGen) {
  if (!origSetVideoZoomFactor || !selSetZoom) return;
  if (!alreadyLocked && origGetVideoZoomFactor && selGetZoom) {
    double cur = origGetVideoZoomFactor(self, selGetZoom);
    if (fabs(cur - digital) < 1e-4) return;
  }
  if (alreadyLocked) {
    if (expectedRampGen != 0 || expectedOpGen != 0) {
      pthread_mutex_lock(&rampLock);
      BOOL stillValid = isZoomOpValidLocked(expectedRampGen, expectedOpGen);
      pthread_mutex_unlock(&rampLock);
      if (!stillValid) return;
    }
    origSetVideoZoomFactor(self, selSetZoom, digital);
    return;
  }
  if (!selLockForConfig || !selUnlockForConfig) return;
  NSError *err = nil;
  BOOL locked = ((BOOL (*)(id, SEL, NSError **))objc_msgSend)(self, selLockForConfig, &err);
  if (!locked) return;
  BOOL stillValid = YES;
  if (expectedRampGen != 0 || expectedOpGen != 0) {
    pthread_mutex_lock(&rampLock);
    stillValid = isZoomOpValidLocked(expectedRampGen, expectedOpGen);
    pthread_mutex_unlock(&rampLock);
  }
  if (stillValid) origSetVideoZoomFactor(self, selSetZoom, digital);
  ((void (*)(id, SEL))objc_msgSend)(self, selUnlockForConfig);
}

static void publishRampingKvoStart(id device, uint64_t expectedGen) {
  pthread_mutex_lock(&rampLock);
  BOOL alreadyOn = (rampingKvoDevice == device);
  BOOL stillActive = (activeRampGen == expectedGen && activeRampDevice == device);
  pthread_mutex_unlock(&rampLock);
  if (!alreadyOn && stillActive) {
    [device willChangeValueForKey:@"rampingVideoZoom"];
    id oldKvo = nil;
    pthread_mutex_lock(&rampLock);
    if (activeRampGen == expectedGen && activeRampDevice == device && rampingKvoDevice != device) {
      oldKvo = rampingKvoDevice;
      rampingKvoDevice = [device retain];
    }
    pthread_mutex_unlock(&rampLock);
    [device didChangeValueForKey:@"rampingVideoZoom"];
    [oldKvo release];
  }
}

static void publishRampingKvoStop(id device) {
  pthread_mutex_lock(&rampLock);
  BOOL needKvo = (rampingKvoDevice == device);
  pthread_mutex_unlock(&rampLock);
  if (needKvo) {
    [device willChangeValueForKey:@"rampingVideoZoom"];
    id oldKvo = nil;
    pthread_mutex_lock(&rampLock);
    if (rampingKvoDevice == device && activeRampDevice != device) {
      oldKvo = rampingKvoDevice;
      rampingKvoDevice = nil;
    }
    pthread_mutex_unlock(&rampLock);
    [device didChangeValueForKey:@"rampingVideoZoom"];
    [oldKvo release];
  }
}

static void stopActiveRamp(id notifyDevice, uint64_t expectedGen) {
  dispatch_source_t timer = NULL;
  id device = nil;
  pthread_mutex_lock(&rampLock);
  BOOL match = activeRampTimer != NULL &&
               (!notifyDevice || activeRampDevice == notifyDevice) &&
               (expectedGen == 0 || activeRampGen == expectedGen);
  if (match) {
    timer = activeRampTimer;
    device = activeRampDevice;
    activeRampTimer = NULL;
    activeRampDevice = nil;
    activeRampGen = 0;
    activeRampConnGen = 0;
    activeRampTailRetries = 0;
  }
  pthread_mutex_unlock(&rampLock);
  if (timer) {
    dispatch_source_cancel(timer);
    dispatch_release(timer);
  }
  if (device) {
    publishRampingKvoStop(device);
    [device release];
  }
}

static double currentDisplayedZoom(id self) {
  double value = 1.0;
  if (readHardwareZoom(self, &value)) return value;
  return origGetVideoZoomFactor && selGetZoom ? origGetVideoZoomFactor(self, selGetZoom) : 1.0;
}

static ZoomSendResult applyHardwareZoomStep(id self, double factor, BOOL alreadyLocked,
                                            uint64_t expectedRampGen, uint64_t expectedOpGen,
                                            uint64_t expectedConnGen, uint64_t *outConnGen) {
  if (!isRearDevice(self)) return ZoomSendUnsupported;
  double digital = 1.0;
  if (expectedRampGen != 0 || expectedOpGen != 0) {
    pthread_mutex_lock(&rampLock);
    BOOL valid = isZoomOpValidLocked(expectedRampGen, expectedOpGen);
    pthread_mutex_unlock(&rampLock);
    if (!valid) return ZoomSendStale;
  }
  uint64_t connGen = 0;
  if (!hostSupportsHardwareZoom(expectedConnGen == 0, expectedConnGen, &connGen))
    return ZoomSendUnsupported;
  if (outConnGen) *outConnGen = connGen;
  // Notify KVO before changing hardwareZoomKey so observers reading the old value see the
  // previous zoom factor, while keeping locks unheld across reentrant observer callbacks.
  [self willChangeValueForKey:@"videoZoomFactor"];
  ZoomSendResult res = commitHardwareZoom(
      self, factor, &digital, expectedRampGen, expectedOpGen, expectedConnGen, outConnGen);
  if (res == ZoomSendOk) {
    setDigitalCrop(self, digital, alreadyLocked, expectedRampGen, expectedOpGen);
  }
  [self didChangeValueForKey:@"videoZoomFactor"];
  return res;
}

static void scheduleDirectZoomRetry(id self, double factor, uint64_t opGen, uint64_t connGen,
                                    int remaining) {
  if (remaining <= 0 || connGen == 0) return;
  id retained = [self retain];
  dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 16 * NSEC_PER_MSEC), getRampQueue(), ^{
    pthread_mutex_lock(&rampLock);
    BOOL stillLatest = (activeOpGen == opGen && activeRampTimer == NULL);
    pthread_mutex_unlock(&rampLock);
    if (stillLatest) {
      ZoomSendResult res = applyHardwareZoomStep(retained, factor, NO, 0, opGen, connGen, NULL);
      if (res == ZoomSendBusy && remaining > 1) {
        scheduleDirectZoomRetry(retained, factor, opGen, connGen, remaining - 1);
      }
    }
    [retained release];
  });
}

static ZoomSendResult startHardwareRamp(id self, double targetFactor, double durationSec) {
  if (!isRearDevice(self) || isnan(targetFactor) || isinf(targetFactor) || targetFactor <= 0.0)
    return ZoomSendUnsupported;
  pthread_mutex_lock(&rampLock);
  uint64_t opGen = ++activeOpGen;
  pthread_mutex_unlock(&rampLock);
  stopActiveRamp(nil, 0);
  uint64_t connGen = 0;
  if (!hostSupportsHardwareZoom(YES, 0, &connGen)) return ZoomSendUnsupported;
  if (origCancelVideoZoomRamp && selCancelRamp)
    origCancelVideoZoomRamp(self, selCancelRamp);

  double startFactor = currentDisplayedZoom(self);
  if (startFactor <= 0.0 || isnan(startFactor) || isinf(startFactor)) startFactor = 1.0;
  if (durationSec <= 0.016 || fabs(targetFactor - startFactor) < 0.01) {
    ZoomSendResult res = applyHardwareZoomStep(self, targetFactor, YES, 0, opGen, connGen, NULL);
    if (res == ZoomSendBusy) scheduleDirectZoomRetry(self, targetFactor, opGen, connGen, 5);
    return res;
  }

  // Apply the starting step while holding the caller's configuration lock so
  // underlying digital zoom is aligned immediately before the timer ticks, keeping
  // the negotiated connection generation so a replaced stream is never overtaken.
  ZoomSendResult startRes = applyHardwareZoomStep(self, startFactor, YES, 0, opGen, connGen, NULL);
  if (startRes == ZoomSendUnsupported || startRes == ZoomSendStale) return startRes;

  // Run timed ramp steps on a dedicated serial background queue so timer ticks never block
  // the Camera.app main thread or deadlock against CAMCaptureEngine's configuration lock.
  dispatch_source_t timer = dispatch_source_create(
      DISPATCH_SOURCE_TYPE_TIMER, 0, 0, getRampQueue());
  if (!timer) {
    ZoomSendResult res = applyHardwareZoomStep(self, targetFactor, YES, 0, opGen, connGen, NULL);
    if (res == ZoomSendBusy) scheduleDirectZoomRetry(self, targetFactor, opGen, connGen, 5);
    return res;
  }

  uint64_t myGen = 0;
  pthread_mutex_lock(&rampLock);
  myGen = ++nextRampGen;
  pthread_mutex_unlock(&rampLock);

  dispatch_source_set_timer(timer, dispatch_time(DISPATCH_TIME_NOW, 16 * NSEC_PER_MSEC),
                            16 * NSEC_PER_MSEC, 4 * NSEC_PER_MSEC);
  dispatch_source_set_event_handler(timer, ^{
    id dev = nil;
    double from = 1.0, to = 1.0, dur = 0.0;
    uint64_t startNs = 0;
    uint64_t boundConnGen = 0;
    pthread_mutex_lock(&rampLock);
    if (activeRampGen == myGen && activeRampTimer == timer && activeRampDevice) {
      dev = [activeRampDevice retain];
      from = activeRampFrom;
      to = activeRampTo;
      dur = activeRampDuration;
      startNs = activeRampStartNs;
      boundConnGen = activeRampConnGen;
    }
    pthread_mutex_unlock(&rampLock);
    if (!dev) return;

    double elapsed = (double)(zoomNowNs() - startNs) / 1e9;
    double progress = dur > 0.0 ? elapsed / dur : 1.0;
    double step = rampFactorAt(from, to, progress);

    ZoomSendResult res = applyHardwareZoomStep(dev, step, NO, myGen, opGen, boundConnGen, NULL);
    BOOL shouldStop = (res == ZoomSendUnsupported || res == ZoomSendStale);
    if (!shouldStop && progress >= 1.0) {
      if (res == ZoomSendOk) {
        shouldStop = YES;
      } else {
        pthread_mutex_lock(&rampLock);
        if (activeRampGen == myGen) {
          activeRampTailRetries++;
          shouldStop = (activeRampTailRetries >= 5);
        }
        pthread_mutex_unlock(&rampLock);
      }
    }
    if (shouldStop) stopActiveRamp(dev, myGen);
    [dev release];
  });

  // Activate the timer while holding rampLock before publishing it or firing KVO so
  // a reentrant cancellation can never release a suspended dispatch source.
  dispatch_source_t prevTimer = NULL;
  id prevDevice = nil;
  id retained = [self retain];
  pthread_mutex_lock(&rampLock);
  if (activeOpGen != opGen) {
    pthread_mutex_unlock(&rampLock);
    dispatch_source_cancel(timer);
    dispatch_resume(timer);
    dispatch_release(timer);
    [retained release];
    return ZoomSendStale;
  }
  prevTimer = activeRampTimer;
  prevDevice = activeRampDevice;
  activeRampTimer = timer;
  activeRampDevice = retained;
  activeRampGen = myGen;
  activeRampConnGen = connGen;
  activeRampFrom = startFactor;
  activeRampTo = targetFactor;
  activeRampDuration = durationSec;
  activeRampStartNs = zoomNowNs();
  activeRampTailRetries = 0;
  dispatch_resume(timer);
  pthread_mutex_unlock(&rampLock);

  if (prevTimer) {
    dispatch_source_cancel(prevTimer);
    dispatch_release(prevTimer);
  }
  if (prevDevice) {
    publishRampingKvoStop(prevDevice);
    [prevDevice release];
  }

  publishRampingKvoStart(self, myGen);
  return ZoomSendOk;
}

static double hookedGetVideoZoomFactor(id self, SEL cmd) {
  if (isRearDevice(self)) {
    double value = 1.0;
    if (readHardwareZoom(self, &value)) return value;
  }
  return origGetVideoZoomFactor(self, cmd);
}

static BOOL hookedIsRampingVideoZoom(id self, SEL cmd) {
  pthread_mutex_lock(&rampLock);
  BOOL ours = (rampingKvoDevice == self);
  pthread_mutex_unlock(&rampLock);
  if (ours) return YES;
  return origIsRampingVideoZoom ? origIsRampingVideoZoom(self, cmd) : NO;
}

static void hookedSetVideoZoomFactor(id self, SEL cmd, double factor) {
  if (isRearDevice(self)) {
      pthread_mutex_lock(&rampLock);
    uint64_t opGen = ++activeOpGen;
    pthread_mutex_unlock(&rampLock);
    stopActiveRamp(nil, 0);
    uint64_t connGen = 0;
    ZoomSendResult res = applyHardwareZoomStep(self, factor, YES, 0, opGen, 0, &connGen);
    if (res == ZoomSendOk) {
      // Keep AVFoundation's own state/observers in sync when the requested factor is
      // already 1.0 (the guest's logical .5x on the separate ultra-wide graph). Without
      // this, CameraUI tears down the preview graph right after forwarding zoom=0.5.
      if (fabs(factor - 1.0) < 0.001 && origSetVideoZoomFactor) {
        cameraZoomLog("camera-zoom sync guest factor=1.000");
        origSetVideoZoomFactor(self, cmd, factor);
      }
      return;
    }
    if (res == ZoomSendStale) return;
    if (res == ZoomSendBusy) {
      scheduleDirectZoomRetry(self, factor, opGen, connGen, 5);
      return;
    }
    clearHardwareZoom(self);
  }
  origSetVideoZoomFactor(self, cmd, factor);
}

static void hookedRampToVideoZoomFactor(id self, SEL cmd, double factor, float rate) {
  cameraZoomLog("rampToVideoZoomFactor factor=%.3f rate=%.3f", factor, (double)rate);
  double dur = rampDurationForRate(currentDisplayedZoom(self), factor, (double)rate);
  if (startHardwareRamp(self, factor, dur) == ZoomSendUnsupported) {
    clearHardwareZoom(self);
    origRampToVideoZoomFactor(self, cmd, factor, rate);
  }
}

static void hookedRampToVideoZoomFactorRateD(id self, SEL cmd, double factor, double rate) {
  double dur = rampDurationForRate(currentDisplayedZoom(self), factor, rate);
  if (startHardwareRamp(self, factor, dur) == ZoomSendUnsupported) {
    clearHardwareZoom(self);
    origRampToVideoZoomFactorRateD(self, cmd, factor, rate);
  }
}

static void hookedRampToVideoZoomFactorTuningF(id self, SEL cmd, float factor, NSInteger tuning) {
  if (startHardwareRamp(self, (double)factor, 0.18) == ZoomSendUnsupported) {
    clearHardwareZoom(self);
    origRampToVideoZoomFactorTuningF(self, cmd, factor, tuning);
  }
}

static void hookedRampExpToVideoZoomFactorF(id self, SEL cmd, float factor, double duration) {
  if (startHardwareRamp(self, (double)factor, duration) == ZoomSendUnsupported) {
    clearHardwareZoom(self);
    origRampExpToVideoZoomFactorF(self, cmd, factor, duration);
  }
}

static void hookedCancelVideoZoomRamp(id self, SEL cmd) {
  if (isRearDevice(self)) {
    pthread_mutex_lock(&rampLock);
    ++activeOpGen;
    pthread_mutex_unlock(&rampLock);
    stopActiveRamp(self, 0);
  }
  if (origCancelVideoZoomRamp) origCancelVideoZoomRamp(self, cmd);
}

// Forward rear camera zoom changes in Camera.app to Android's Camera2 CONTROL_ZOOM_RATIO
// via /dev/idroid-camera-zoom so multi-lens devices switch physical sensors optically
// instead of digitally cropping the 1x wide stream inside iOS.
static void installHardwareZoomForwarding(void) {
  if (hooksInstalled) return;
  Class cls = NSClassFromString(@"AVCaptureFigVideoDevice");
  if (!cls) cls = NSClassFromString(@"AVCaptureDevice");
  if (!cls) { cameraZoomLog("camera-zoom forwarding unavailable class=nil"); return; }
  selPosition = NSSelectorFromString(@"position");
  selGetZoom = NSSelectorFromString(@"videoZoomFactor");
  selSetZoom = NSSelectorFromString(@"setVideoZoomFactor:");
  selCancelRamp = NSSelectorFromString(@"cancelVideoZoomRamp");
  selLockForConfig = NSSelectorFromString(@"lockForConfiguration:");
  selUnlockForConfig = NSSelectorFromString(@"unlockForConfiguration");
  Method getM = class_getInstanceMethod(cls, selGetZoom);
  Method setM = class_getInstanceMethod(cls, selSetZoom);
  Method rampM = class_getInstanceMethod(cls, NSSelectorFromString(@"rampToVideoZoomFactor:withRate:"));
  Method rampTuningM = class_getInstanceMethod(cls, NSSelectorFromString(@"rampToVideoZoomFactor:withTuning:"));
  Method rampExpM = class_getInstanceMethod(cls, NSSelectorFromString(@"rampExponentiallyToVideoZoomFactor:withDuration:"));
  Method cancelM = class_getInstanceMethod(cls, selCancelRamp);
  Method rampingM = class_getInstanceMethod(cls, NSSelectorFromString(@"isRampingVideoZoom"));
  if (!getM || !setM) { cameraZoomLog("camera-zoom forwarding unavailable method=nil"); return; }
  if (strcmp(method_getTypeEncoding(getM), "d16@0:8") ||
      strcmp(method_getTypeEncoding(setM), "v24@0:8d16")) {
    cameraZoomLog("camera-zoom forwarding unavailable encoding");
    return;
  }
  hooksInstalled = YES;
  origGetVideoZoomFactor = (void *)method_setImplementation(getM, (IMP)hookedGetVideoZoomFactor);
  origSetVideoZoomFactor = (void *)method_setImplementation(setM, (IMP)hookedSetVideoZoomFactor);
  if (rampM) {
    const char *enc = method_getTypeEncoding(rampM);
    if (enc && !strcmp(enc, "v28@0:8d16f24"))
      origRampToVideoZoomFactor = (void *)method_setImplementation(rampM, (IMP)hookedRampToVideoZoomFactor);
    else if (enc && !strcmp(enc, "v32@0:8d16d24"))
      origRampToVideoZoomFactorRateD = (void *)method_setImplementation(rampM, (IMP)hookedRampToVideoZoomFactorRateD);
  }
  if (rampTuningM) {
    const char *enc = method_getTypeEncoding(rampTuningM);
    if (enc && !strcmp(enc, "v28@0:8f16q20"))
      origRampToVideoZoomFactorTuningF =
          (void *)method_setImplementation(rampTuningM, (IMP)hookedRampToVideoZoomFactorTuningF);
  }
  if (rampExpM) {
    const char *enc = method_getTypeEncoding(rampExpM);
    if (enc && !strcmp(enc, "v28@0:8f16d20"))
      origRampExpToVideoZoomFactorF =
          (void *)method_setImplementation(rampExpM, (IMP)hookedRampExpToVideoZoomFactorF);
  }
  if (cancelM)
    origCancelVideoZoomRamp = (void *)method_setImplementation(cancelM, (IMP)hookedCancelVideoZoomRamp);
  if (rampingM && !strcmp(method_getTypeEncoding(rampingM), "B16@0:8"))
    origIsRampingVideoZoom = (void *)method_setImplementation(rampingM, (IMP)hookedIsRampingVideoZoom);
  cameraZoomLog("camera-zoom forwarding installed");
}

// CameraUI on 22G100 (-[CAMLiquidShutterRenderer initWithDevice:commandQueue:pixelFormat:])
// loads ShutterLiquid.metallib as an MTLBinaryArchive. That file is a Mach-O-wrapped metallib,
// which the guest Metal bundle's binary archive reader does not recognize and answers nil for.
// CameraUI does not handle that nil: it puts the archive into +[NSArray arrayWithObjects:count:],
// which throws NSInvalidArgumentException. For a descriptor with no URL the same device returns
// an empty archive, and CameraUI's own pipeline fallback then drops binaryArchives and compiles
// from the default library. Translate a rejected .metallib URL into that empty archive; other
// archive requests keep the device's answer unchanged.

typedef enum {
  ArchiveHookNotInstalled = 0,
  ArchiveHookInstalling = 1,
  ArchiveHookInstalled = 2,
  ArchiveHookFailed = 3,
} ArchiveHookState;

#define MAX_ARCHIVE_HOOK_CLASSES 32

typedef struct {
  Class targetClass;
  IMP originalIMP;
  ArchiveHookState state;
  char lastError[256];
} ArchiveHookRecord;

static ArchiveHookRecord archiveHookRecords[MAX_ARCHIVE_HOOK_CLASSES];
static size_t archiveHookRecordCount = 0;
static pthread_mutex_t archiveHookLock = PTHREAD_MUTEX_INITIALIZER;
static unsigned archiveHookInstallCount = 0;
static char archiveHookLastError[256] = "";

static ArchiveHookRecord *findArchiveHookRecordLocked(Class targetClass) {
  for (size_t i = 0; i < archiveHookRecordCount; ++i) {
    if (archiveHookRecords[i].targetClass == targetClass) return &archiveHookRecords[i];
  }
  return NULL;
}

static void recordArchiveHookFailureLocked(Class targetClass, ArchiveHookRecord *record,
                                           const char *format, ...)
    __attribute__((format(printf, 3, 4)));
static void recordArchiveHookFailureLocked(Class targetClass, ArchiveHookRecord *record,
                                           const char *format, ...) {
  char reason[256];
  va_list args;
  va_start(args, format);
  vsnprintf(reason, sizeof reason, format, args);
  va_end(args);
  snprintf(archiveHookLastError, sizeof archiveHookLastError, "%s", reason);
  if (record != NULL) {
    record->state = ArchiveHookFailed;
    snprintf(record->lastError, sizeof record->lastError, "%s", reason);
  }
  cameraZoomLog("archive hook NOT installed on %s: %s", class_getName(targetClass), reason);
}

static Method findDirectInstanceMethod(Class cls, SEL selector) {
  unsigned int count = 0;
  Method *methods = class_copyMethodList(cls, &count);
  Method found = NULL;
  for (unsigned int i = 0; i < count; ++i) {
    if (sel_isEqual(method_getName(methods[i]), selector)) {
      found = methods[i];
      break;
    }
  }
  free(methods);
  return found;
}

static BOOL validateArchiveHookMethod(Method method, const char *class_name,
                                      char *reason, size_t reason_size) {
  if (method == NULL) {
    snprintf(reason, reason_size, "method not found");
    return NO;
  }
  if (method_getImplementation(method) == NULL) {
    snprintf(reason, reason_size, "method has NULL IMP");
    return NO;
  }
  const char *encoding = method_getTypeEncoding(method);
  if (encoding == NULL) {
    snprintf(reason, reason_size, "method has NULL type encoding");
    return NO;
  }
  unsigned int arguments = method_getNumberOfArguments(method);
  if (arguments != 4) {
    snprintf(reason, reason_size, "unexpected argument count %u (expected 4); encoding=%s",
             arguments, encoding);
    return NO;
  }
  char return_type[64] = {0};
  method_getReturnType(method, return_type, sizeof return_type);
  if (return_type[0] != '@' || return_type[1] != '\0') {
    snprintf(reason, reason_size, "unexpected return type \"%s\"; encoding=%s",
             return_type, encoding);
    return NO;
  }
  char argument_type[64] = {0};
  method_getArgumentType(method, 0, argument_type, sizeof argument_type);
  if (argument_type[0] != '@') {
    snprintf(reason, reason_size, "unexpected self type \"%s\"; encoding=%s",
             argument_type, encoding);
    return NO;
  }
  method_getArgumentType(method, 1, argument_type, sizeof argument_type);
  if (argument_type[0] != ':') {
    snprintf(reason, reason_size, "unexpected selector type \"%s\"; encoding=%s",
             argument_type, encoding);
    return NO;
  }
  method_getArgumentType(method, 2, argument_type, sizeof argument_type);
  if (argument_type[0] != '@') {
    snprintf(reason, reason_size, "descriptor argument is not an object (\"%s\"); encoding=%s",
             argument_type, encoding);
    return NO;
  }
  method_getArgumentType(method, 3, argument_type, sizeof argument_type);
  if (argument_type[0] != '^') {
    snprintf(reason, reason_size, "error argument is not a pointer (\"%s\"); encoding=%s",
             argument_type, encoding);
    return NO;
  }
  (void)class_name;
  return YES;
}

static IMP originalArchiveIMPForSelf(id self) {
  Class cls = object_getClass(self);
  IMP original = NULL;
  pthread_mutex_lock(&archiveHookLock);
  for (Class current = cls; current != Nil; current = class_getSuperclass(current)) {
    ArchiveHookRecord *record = findArchiveHookRecordLocked(current);
    if (record != NULL && record->originalIMP != NULL) {
      original = record->originalIMP;
      break;
    }
  }
  pthread_mutex_unlock(&archiveHookLock);
  return original;
}

static id newArchiveFallback(id self, SEL cmd, id descriptor, NSError **error) {
  IMP original = originalArchiveIMPForSelf(self);
  if (original == NULL) {
    cameraZoomLog("archive fallback has no saved original IMP for %s; returning nil",
                  class_getName(object_getClass(self)));
    return nil;
  }
  id archive = ((id (*)(id, SEL, id, NSError **))original)(self, cmd, descriptor, error);
  if (archive != nil || descriptor == nil) return archive;
  SEL urlSelector = NSSelectorFromString(@"url");
  if (![descriptor respondsToSelector:urlSelector]) return nil;
  NSURL *url = [descriptor valueForKey:@"url"];
  if (![url isKindOfClass:[NSURL class]] || !url.isFileURL ||
      [url.pathExtension caseInsensitiveCompare:@"metallib"] != NSOrderedSame)
    return nil;
  Class descriptorClass = NSClassFromString(@"MTLBinaryArchiveDescriptor");
  if (descriptorClass == Nil) return nil;
  id emptyDescriptor = [[descriptorClass alloc] init];
  if (emptyDescriptor == nil) return nil;
  id fallback = ((id (*)(id, SEL, id, NSError **))original)(self, cmd, emptyDescriptor, error);
  if (fallback != nil) {
    if (error != NULL) *error = nil;
    cameraZoomLog("%s rejected by Metal; using empty archive",
                  url.lastPathComponent.UTF8String ?: "metallib");
  }
  return fallback;
}

static BOOL installArchiveHookOnDevice(id device) {
  if (device == nil) return NO;
  Class deviceClass = object_getClass(device);
  if (deviceClass == Nil) return NO;
  SEL selector = NSSelectorFromString(@"newBinaryArchiveWithDescriptor:error:");

  pthread_mutex_lock(&archiveHookLock);
  ArchiveHookRecord *record = findArchiveHookRecordLocked(deviceClass);
  if (record != NULL) {
    BOOL installed = record->state == ArchiveHookInstalled;
    pthread_mutex_unlock(&archiveHookLock);
    return installed;
  }
  if (archiveHookRecordCount >= MAX_ARCHIVE_HOOK_CLASSES) {
    recordArchiveHookFailureLocked(deviceClass, NULL, "archive hook class table is full (%d)",
                                   MAX_ARCHIVE_HOOK_CLASSES);
    pthread_mutex_unlock(&archiveHookLock);
    return NO;
  }
  record = &archiveHookRecords[archiveHookRecordCount++];
  memset(record, 0, sizeof *record);
  record->targetClass = deviceClass;
  record->state = ArchiveHookInstalling;

  Method resolved = class_getInstanceMethod(deviceClass, selector);
  char reason[256] = {0};
  if (!validateArchiveHookMethod(resolved, class_getName(deviceClass), reason, sizeof reason)) {
    recordArchiveHookFailureLocked(deviceClass, record, "%s", reason);
    pthread_mutex_unlock(&archiveHookLock);
    return NO;
  }
  IMP original = method_getImplementation(resolved);
  if (original == (IMP)newArchiveFallback) {
    // The class already executes this exact hook, normally by inheriting a hooked superclass.
    // Reuse the ancestor's saved original so a subclass override never calls itself recursively.
    for (Class current = class_getSuperclass(deviceClass);
         current != Nil; current = class_getSuperclass(current)) {
      ArchiveHookRecord *ancestor = findArchiveHookRecordLocked(current);
      if (ancestor != NULL && ancestor->originalIMP != NULL) {
        original = ancestor->originalIMP;
        break;
      }
    }
    if (original == (IMP)newArchiveFallback || original == NULL) {
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "method already points to archive fallback without saved IMP");
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
  }

  // Publish the original IMP before exposing the replacement so a concurrent message to
  // an already-hooked instance can never observe the shim without its saved original.
  record->originalIMP = original;
  Method direct = findDirectInstanceMethod(deviceClass, selector);
  if (direct != NULL) {
    IMP current = method_getImplementation(direct);
    if (current == (IMP)newArchiveFallback) {
      record->originalIMP = NULL;
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "method already points to archive fallback without record");
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
    IMP replaced = method_setImplementation(direct, (IMP)newArchiveFallback);
    if (replaced == NULL || replaced != original) {
      if (replaced != NULL) method_setImplementation(direct, replaced);
      record->originalIMP = NULL;
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "concurrent IMP change (expected=%p actual=%p)",
                                     (void *)original, (void *)replaced);
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
  } else {
    const char *encoding = method_getTypeEncoding(resolved);
    if (!class_addMethod(deviceClass, selector, (IMP)newArchiveFallback, encoding)) {
      record->originalIMP = NULL;
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "could not add class-local override; encoding=%s",
                                     encoding);
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
  }

  record->state = ArchiveHookInstalled;
  archiveHookInstallCount++;
  cameraZoomLog("archive hook installed: class=%s original=%p encoding=%s",
                class_getName(deviceClass), (void *)original,
                method_getTypeEncoding(resolved) ?: "<null>");
  pthread_mutex_unlock(&archiveHookLock);
  return YES;
}

// The Metal device exists only after CameraUI has created it. Hook CameraUI's shutter renderer
// initializer (loaded with Camera.app) to install the device hook just before the archive load.
typedef enum {
  ShutterHookNotInstalled = 0,
  ShutterHookInstalling = 1,
  ShutterHookInstalled = 2,
  ShutterHookFailed = 3,
} ShutterHookState;

static ShutterHookState shutterHookState = ShutterHookNotInstalled;
static char shutterHookLastError[256] = "";
static IMP originalShutterInit = NULL;
static pthread_mutex_t shutterHookLock = PTHREAD_MUTEX_INITIALIZER;
static unsigned shutterHookInstallCount = 0;
static BOOL shutterHookPendingLogged = NO;

static const char *kExpectedShutterInitEncoding = "@40@0:8@16@24Q32";

static const char *shutterHookStateName(ShutterHookState state) __attribute__((unused));
static const char *shutterHookStateName(ShutterHookState state) {
  switch (state) {
    case ShutterHookNotInstalled: return "NOT_INSTALLED";
    case ShutterHookInstalling: return "INSTALLING";
    case ShutterHookInstalled: return "INSTALLED";
    case ShutterHookFailed: return "FAILED";
  }
  return "UNKNOWN";
}

static id shutterInitShim(id self, SEL cmd, id device, id commandQueue, NSUInteger pixelFormat) {
  if (!installArchiveHookOnDevice(device) && device != nil) {
    cameraZoomLog("archive hook unavailable for %s; continuing with original Metal behavior",
                  class_getName(object_getClass(device)));
  }
  IMP original = __atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE);
  if (original == NULL) {
    cameraZoomLog("shutter initializer reached without saved original IMP; returning nil");
    return nil;
  }
  return ((id (*)(id, SEL, id, id, NSUInteger))original)(
      self, cmd, device, commandQueue, pixelFormat);
}

static BOOL validateShutterInitMethod(Class targetClass, Method method,
                                      char *reason, size_t reason_size) {
  if (method == NULL) {
    snprintf(reason, reason_size, "method not found on %s", class_getName(targetClass));
    return NO;
  }
  if (method_getImplementation(method) == NULL) {
    snprintf(reason, reason_size, "method has NULL IMP; class=%s encoding=%s",
             class_getName(targetClass), method_getTypeEncoding(method) ?: "<null>");
    return NO;
  }
  const char *encoding = method_getTypeEncoding(method);
  if (encoding == NULL) {
    snprintf(reason, reason_size, "method has NULL type encoding; class=%s",
             class_getName(targetClass));
    return NO;
  }
  unsigned int arguments = method_getNumberOfArguments(method);
  if (arguments != 5) {
    snprintf(reason, reason_size,
             "unexpected argument count %u (expected 5 including self/_cmd); actual encoding=%s",
             arguments, encoding);
    return NO;
  }
  char return_type[64] = {0};
  method_getReturnType(method, return_type, sizeof return_type);
  if (return_type[0] != '@' || return_type[1] != '\0') {
    snprintf(reason, reason_size, "unexpected return type \"%s\"; actual encoding=%s",
             return_type, encoding);
    return NO;
  }
  const char expected_argument_types[5] = {'@', ':', '@', '@', 'Q'};
  for (unsigned int i = 0; i < 5; ++i) {
    char argument_type[64] = {0};
    method_getArgumentType(method, i, argument_type, sizeof argument_type);
    if (argument_type[0] != expected_argument_types[i]) {
      snprintf(reason, reason_size,
               "argument %u type \"%s\" does not match expected '%c'; actual encoding=%s",
               i, argument_type, expected_argument_types[i], encoding);
      return NO;
    }
  }
  if (sizeof(NSUInteger) != 8) {
    snprintf(reason, reason_size, "NSUInteger is not 64-bit; ABI cannot match %s",
             kExpectedShutterInitEncoding);
    return NO;
  }
  if (strcmp(encoding, kExpectedShutterInitEncoding) != 0) {
    snprintf(reason, reason_size, "ABI type encoding mismatch: expected=%s actual=%s",
             kExpectedShutterInitEncoding, encoding);
    return NO;
  }
  return YES;
}

static BOOL installShutterHook(void) {
  pthread_mutex_lock(&shutterHookLock);
  if (shutterHookState == ShutterHookInstalled) {
    pthread_mutex_unlock(&shutterHookLock);
    return YES;
  }
  if (shutterHookState == ShutterHookFailed) {
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }
  if (shutterHookState == ShutterHookInstalling) {
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  Class cameraUI = NSClassFromString(@"CAMLiquidShutterRenderer");
  if (cameraUI == Nil) {
    shutterHookState = ShutterHookNotInstalled;
    if (!shutterHookPendingLogged) {
      cameraZoomLog("shutter hook pending: CameraUI class CAMLiquidShutterRenderer is not registered yet");
      shutterHookPendingLogged = YES;
    }
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  shutterHookState = ShutterHookInstalling;
  SEL selector = NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:");
  Method resolved = class_getInstanceMethod(cameraUI, selector);
  Method direct = findDirectInstanceMethod(cameraUI, selector);
  if (direct == NULL) {
    if (resolved == NULL) {
      snprintf(shutterHookLastError, sizeof shutterHookLastError,
               "selector initWithDevice:commandQueue:pixelFormat: not found on CAMLiquidShutterRenderer");
    } else {
      snprintf(shutterHookLastError, sizeof shutterHookLastError,
               "method is inherited from %s; refusing to modify superclass",
               class_getName(class_getSuperclass(cameraUI)));
    }
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  IMP current = method_getImplementation(direct);
  if (current == (IMP)shutterInitShim) {
    IMP saved = __atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE);
    if (saved != NULL) {
      shutterHookState = ShutterHookInstalled;
      pthread_mutex_unlock(&shutterHookLock);
      return YES;
    }
    snprintf(shutterHookLastError, sizeof shutterHookLastError,
             "method already points to shutter shim without a saved original IMP");
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  char reason[256] = {0};
  if (!validateShutterInitMethod(cameraUI, direct, reason, sizeof reason)) {
    snprintf(shutterHookLastError, sizeof shutterHookLastError, "%s", reason);
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  // Publish the original IMP before exposing the shim so any concurrent initializer call
  // enters a valid trampoline instead of observing a NULL function pointer.
  __atomic_store_n(&originalShutterInit, current, __ATOMIC_RELEASE);
  IMP replaced = method_setImplementation(direct, (IMP)shutterInitShim);
  if (replaced == NULL || replaced != current) {
    if (replaced != NULL) method_setImplementation(direct, replaced);
    __atomic_store_n(&originalShutterInit, NULL, __ATOMIC_RELEASE);
    snprintf(shutterHookLastError, sizeof shutterHookLastError,
             "concurrent IMP change while installing (expected=%p actual=%p)",
             (void *)current, (void *)replaced);
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  shutterHookState = ShutterHookInstalled;
  shutterHookInstallCount++;
  shutterHookPendingLogged = NO;
  cameraZoomLog("shutter hook installed: class=CAMLiquidShutterRenderer original=%p encoding=%s",
                (void *)current, method_getTypeEncoding(direct) ?: "<null>");
  pthread_mutex_unlock(&shutterHookLock);
  return YES;
}

// CameraUI is normally linked into Camera.app, and the constructor above sees its
// Objective-C classes already realized. If CameraUI is instead loaded later with dlopen,
// interpose dlopen (dyld __DATA,__interpose) and install the hook after the real dlopen
// returns and before the caller can invoke CAMLiquidShutterRenderer's initializer.
// This is not polling or a fixed sleep: it is one class lookup per outermost dlopen call,
// and becomes a no-op after the hook reaches INSTALLED or FAILED.
static void *(*realCameraZoomDlopen)(const char *, int);
static __thread int cameraZoomDlopenDepth;

static void *cameraZoomDlopen(const char *path, int mode) {
  if (realCameraZoomDlopen == NULL) realCameraZoomDlopen = (void *)dlopen;
  if (realCameraZoomDlopen == (void *)&cameraZoomDlopen) {
    cameraZoomLog("dlopen interposer resolved itself as real dlopen; refusing recursion");
    return NULL;
  }
  cameraZoomDlopenDepth++;
  void *handle = realCameraZoomDlopen(path, mode);
  cameraZoomDlopenDepth--;
  if (cameraZoomDlopenDepth == 0 && handle != NULL) installShutterHook();
  return handle;
}

__attribute__((used)) static struct {
  const void *replacement;
  const void *replacee;
} cameraZoomDlopenInterpose __attribute__((section("__DATA,__interpose"))) = {
  (const void *)&cameraZoomDlopen,
  (const void *)&dlopen,
};

// The 22G100 menu labels map mode 0 to Off, 1 to On and 2 to Auto.
static const NSInteger liveModeOn = 1;
static SEL liveResolvedMode, liveConfiguredGraph, liveGraphSupported;
static void (*originalSetLiveResolvedMode)(id, SEL, NSInteger);
static void (*originalSetLiveConfiguredGraph)(id, SEL, id);
static void (*originalLiveDidAppear)(id, SEL, BOOL);
static void (*originalLiveWillDisappear)(id, SEL, BOOL);
static __unsafe_unretained id liveVisibleController;
static BOOL liveApplicationActive = YES;
static BOOL liveRequested;
static dispatch_queue_t liveStateQueue;
static int liveStateFd = -1; // owned by liveStateQueue

static void publishLiveState(void) {
  BOOL on = liveVisibleController && liveApplicationActive && liveRequested;
  dispatch_async(liveStateQueue, ^{
    if (!on) {
      if (liveStateFd >= 0) close(liveStateFd);
      liveStateFd = -1;
      return;
    }
    if (liveStateFd >= 0) return;
    int fd = open("/dev/idroid-camera-live-state", O_WRONLY | O_CLOEXEC | O_NONBLOCK);
    uint8_t enabled = 1;
    if (fd >= 0 && send(fd, &enabled, 1, MSG_NOSIGNAL | MSG_DONTWAIT) == 1) {
      liveStateFd = fd;
      cameraZoomLog("camera-live native state ON");
    } else if (fd >= 0) {
      close(fd);
    }
  });
}

static void updateLiveState(id owner) {
  if (owner != liveVisibleController) return;
  NSInteger mode = ((NSInteger (*)(id, SEL))objc_msgSend)(owner, liveResolvedMode);
  id graph = ((id (*)(id, SEL))objc_msgSend)(owner, liveConfiguredGraph);
  liveRequested = mode == liveModeOn && graph &&
      ((BOOL (*)(id, SEL, id))objc_msgSend)(owner, liveGraphSupported, graph);
  publishLiveState();
}

static void setLiveResolvedMode(id self, SEL cmd, NSInteger mode) {
  originalSetLiveResolvedMode(self, cmd, mode);
  updateLiveState(self);
}

static void setLiveConfiguredGraph(id self, SEL cmd, id graph) {
  originalSetLiveConfiguredGraph(self, cmd, graph);
  updateLiveState(self);
}

static void liveDidAppear(id self, SEL cmd, BOOL animated) {
  originalLiveDidAppear(self, cmd, animated);
  liveVisibleController = self;
  updateLiveState(self);
}

static void liveWillDisappear(id self, SEL cmd, BOOL animated) {
  if (self == liveVisibleController) {
    liveVisibleController = nil;
    liveRequested = NO;
    publishLiveState();
  }
  originalLiveWillDisappear(self, cmd, animated);
}

static Method cameraMethod(Class cls, SEL sel, const char *encoding) {
  Method method = class_getInstanceMethod(cls, sel);
  return method && !strcmp(method_getTypeEncoding(method), encoding) ? method : NULL;
}

static void installLiveStateHooks(void) {
  if (liveStateQueue) return;
  Class cls = NSClassFromString(@"CAMViewfinderViewController");
  if (!cls) return;
  liveResolvedMode = NSSelectorFromString(@"_resolvedLivePhotoMode");
  liveConfiguredGraph = NSSelectorFromString(@"_configuredGraphConfiguration");
  liveGraphSupported = NSSelectorFromString(@"_isLivePhotoSupportedForGraphConfiguration:");
  Method mode = cameraMethod(cls, NSSelectorFromString(@"_setResolvedLivePhotoMode:"), "v24@0:8q16");
  Method graph = cameraMethod(cls, NSSelectorFromString(@"_setConfiguredGraphConfiguration:"), "v24@0:8@16");
  Method appear = cameraMethod(cls, NSSelectorFromString(@"viewDidAppear:"), "v20@0:8B16");
  Method disappear = cameraMethod(cls, NSSelectorFromString(@"viewWillDisappear:"), "v20@0:8B16");
  if (!mode || !graph || !appear || !disappear ||
      !cameraMethod(cls, liveResolvedMode, "q16@0:8") ||
      !cameraMethod(cls, liveConfiguredGraph, "@16@0:8") ||
      !cameraMethod(cls, liveGraphSupported, "B24@0:8@16")) return;
  liveStateQueue = dispatch_queue_create("dev.idroid.camera-live-state", DISPATCH_QUEUE_SERIAL);
  originalSetLiveResolvedMode = (void *)method_setImplementation(mode, (IMP)setLiveResolvedMode);
  originalSetLiveConfiguredGraph = (void *)method_setImplementation(graph, (IMP)setLiveConfiguredGraph);
  originalLiveDidAppear = (void *)method_setImplementation(appear, (IMP)liveDidAppear);
  originalLiveWillDisappear = (void *)method_setImplementation(disappear, (IMP)liveWillDisappear);
  NSNotificationCenter *center = NSNotificationCenter.defaultCenter;
  [center addObserverForName:@"UIApplicationWillResignActiveNotification"
                     object:nil queue:NSOperationQueue.mainQueue usingBlock:^(NSNotification *note) {
    liveApplicationActive = NO;
    publishLiveState();
  }];
  [center addObserverForName:@"UIApplicationDidBecomeActiveNotification"
                     object:nil queue:NSOperationQueue.mainQueue usingBlock:^(NSNotification *note) {
    liveApplicationActive = YES;
    publishLiveState();
  }];
  cameraZoomLog("camera-live native state hooks installed");
}

static void (*originalPersistStill)(id, SEL, id, id, id, uint32_t, id);
static SEL liveCaptureResult, liveCapturePhoto, livePhotoTimestamp, livePersistenceUUID;
static void (*originalHandleStill)(id, SEL, id, id);

static int64_t liveResultTimestamp(id result) {
  if (![result respondsToSelector:liveCapturePhoto]) return 0;
  id photo = ((id (*)(id, SEL))objc_msgSend)(result, liveCapturePhoto);
  if (![photo respondsToSelector:livePhotoTimestamp]) return 0;
  return liveShotTimestamp(((CMTime (*)(id, SEL))objc_msgSend)(photo, livePhotoTimestamp));
}

static void handleStill(id self, SEL cmd, id request, id result) {
  if (liveRequested)
    cameraZoomLog("camera-live captured native result=%s pts=%lld",
                  object_getClassName(result), (long long)liveResultTimestamp(result));
  originalHandleStill(self, cmd, request, result);
}

static BOOL handOffLiveStill(id localResult) {
  if (![localResult respondsToSelector:liveCaptureResult] ||
      ![localResult respondsToSelector:livePersistenceUUID]) return NO;
  id result = ((id (*)(id, SEL))objc_msgSend)(localResult, liveCaptureResult);
  int64_t stamp = liveResultTimestamp(result);
  if (!stamp) {
    if (liveRequested)
      cameraZoomLog("camera-live native persistence result=%s has no photo timestamp",
                    object_getClassName(result));
    return NO;
  }
  NSString *directory = @IDROID_LIVE_SHOT_DIR;
  NSString *marker = [directory stringByAppendingPathComponent:
      [NSString stringWithFormat:@"pts-%lld", (long long)stamp]];
  NSString *identifier = [NSString stringWithContentsOfFile:marker encoding:NSASCIIStringEncoding error:nil];
  if (!liveShotValidID(identifier.UTF8String, identifier.length)) {
    if (liveRequested)
      cameraZoomLog("camera-live native persistence has no bridge marker pts=%lld", (long long)stamp);
    return NO;
  }
  id uuid = ((id (*)(id, SEL))objc_msgSend)(localResult, livePersistenceUUID);
  NSString *owner = [uuid isKindOfClass:[NSUUID class]] ? [uuid UUIDString] : uuid;
  if (![owner isKindOfClass:[NSString class]] || !owner.length) return NO;
  NSString *shot = [directory stringByAppendingPathComponent:identifier];
  if (![[NSFileManager defaultManager] isReadableFileAtPath:[shot stringByAppendingPathComponent:@"still.jpg"]])
    return NO;
  NSString *claim = [shot stringByAppendingPathComponent:@"claimed"];
  NSString *prior = [NSString stringWithContentsOfFile:claim encoding:NSUTF8StringEncoding error:nil];
  if (prior) return [prior isEqualToString:owner];
  NSString *staged = [shot stringByAppendingPathComponent:
      [NSString stringWithFormat:@".claim-%@", NSUUID.UUID.UUIDString]];
  if (![owner writeToFile:staged atomically:YES encoding:NSUTF8StringEncoding error:nil]) return NO;
  int linked = link(staged.fileSystemRepresentation, claim.fileSystemRepresentation);
  unlink(staged.fileSystemRepresentation);
  if (linked != 0)
    return [[NSString stringWithContentsOfFile:claim encoding:NSUTF8StringEncoding error:nil] isEqualToString:owner];
  cameraZoomLog("camera-live native save delegated pts=%lld capture=%s",
                (long long)stamp, identifier.UTF8String);
  return YES;
}

static void persistStill(id self, SEL cmd, id local, id filtered, id request, uint32_t reason, id identifier) {
  @autoreleasepool {
    if (handOffLiveStill(local)) return;
    originalPersistStill(self, cmd, local, filtered, request, reason, identifier);
  }
}

static void installLivePersistenceHook(void) {
  if (originalPersistStill) return;
  Class controller = NSClassFromString(@"CAMPersistenceController");
  Class localResult = NSClassFromString(@"CAMStillImageLocalPersistenceResult");
  Class captureResult = NSClassFromString(@"CAMStillImageCaptureResult");
  Class photo = NSClassFromString(@"AVCapturePhoto");
  if (!controller || !localResult || !captureResult || !photo) return;
  liveCaptureResult = NSSelectorFromString(@"captureResult");
  liveCapturePhoto = NSSelectorFromString(@"capturePhoto");
  livePhotoTimestamp = NSSelectorFromString(@"timestamp");
  livePersistenceUUID = NSSelectorFromString(@"localPersistenceUUID");
  Method method = cameraMethod(controller, NSSelectorFromString(
      @"_dispatchRemotePersistenceForLocalPersistenceResult:filteredLocalResult:request:powerAssertionReason:loggingIdentifier:"),
      "v52@0:8@16@24@32I40@44");
  Method time = class_getInstanceMethod(photo, livePhotoTimestamp);
  const char *types = time ? method_getTypeEncoding(time) : NULL;
  if (!method || !time || method_getNumberOfArguments(time) != 2 ||
      (!types || (strcmp(types, "{?=qiIq}16@0:8") && strcmp(types, "{CMTime=qiIq}16@0:8"))) ||
      !cameraMethod(localResult, liveCaptureResult, "@16@0:8") ||
      !cameraMethod(localResult, livePersistenceUUID, "@16@0:8") ||
      !cameraMethod(captureResult, liveCapturePhoto, "@16@0:8")) return;
  Method completion = cameraMethod(controller, NSSelectorFromString(
      @"_handleStillImagePersistenceForRequest:withResult:"), "v32@0:8@16@24");
  if (completion) originalHandleStill = (void *)method_setImplementation(completion, (IMP)handleStill);
  originalPersistStill = (void *)method_setImplementation(method, (IMP)persistStill);
  cameraZoomLog("camera-live native persistence hook installed");
}

static BOOL nativeWidePoint, nativeTelePoint;
static void (*originalConfigureZoomControl)(id, SEL, id, BOOL);
static BOOL (*originalViewfinderZoomAllowed)(id, SEL);
static void (*originalReportedMinimumZoom)(id, SEL, id, double);
static void (*originalNativeZoomGesture)(id, SEL, double, NSInteger);
static SEL nativeSetCachedZoom, nativeUpdateZoomUI;
static char logicalUltraWideActive;
static SEL nativeGraphMode, nativeGraphDevice, nativeZoomControl, nativeCurrentGraph;
static SEL nativeBuildPoints, nativeConfigureContinuous, nativeMinZoom, nativeMaxZoom;
static SEL nativeZoomFactor;
static Class nativeZoomPoint;

static BOOL usesLogicalPhotoZoom(id graph) {
  if (!graph || !(nativeWidePoint || nativeTelePoint)) return NO;
  NSInteger mode = ((NSInteger (*)(id, SEL))objc_msgSend)(graph, nativeGraphMode);
  NSInteger device = ((NSInteger (*)(id, SEL))objc_msgSend)(graph, nativeGraphDevice);
  // The 22G100 viewfinder's device-to-position table assigns the rear
  // position to devices 0 and 2–7. The prepared Guest has one rear source.
  return mode == 0 && (device == 0 || (device >= 2 && device <= 7));
}

static NSArray *logicalPhotoFactors(BOOL wide, BOOL tele, double ceiling) {
  NSMutableArray *zoom = [NSMutableArray array];
  if (wide) [zoom addObject:@0.5];
  [zoom addObject:@1];
  [zoom addObject:@2];
  if (tele && ceiling > 5) [zoom addObject:@5];
  [zoom addObject:@(ceiling)];
  return zoom;
}

static void configureLogicalPhotoZoom(id self, SEL cmd, id graph, BOOL animated) {
  originalConfigureZoomControl(self, cmd, graph, animated);
  if (!usesLogicalPhotoZoom(graph)) return;
  id control = ((id (*)(id, SEL))objc_msgSend)(self, nativeZoomControl);
  if (!control) return;
  double ceiling = camera2PhotoZoomMax >= 5.0 ? nativePhotoZoomLimit(10.0, camera2PhotoZoomMax) : 10.0;
  NSArray *factors = logicalPhotoFactors(nativeWidePoint, nativeTelePoint, ceiling);
  NSArray *points = ((id (*)(id, SEL, id, id, id))objc_msgSend)(
      nativeZoomPoint, nativeBuildPoints, factors, factors, nil);
  double current = ((double (*)(id, SEL))objc_msgSend)(control, nativeZoomFactor);
  double minimum = nativeWidePoint ? 0.5 : 1.0;
  current = isfinite(current) && current > 0 ? fmax(minimum, fmin(current, ceiling)) : 1.0;
  BOOL accepted = ((BOOL (*)(id, SEL, double, id, BOOL, BOOL, BOOL))objc_msgSend)(
      control, nativeConfigureContinuous, current, points, NO, NO, animated);
  if (!accepted) return;
  ((void (*)(id, SEL, double))objc_msgSend)(control, nativeMinZoom, minimum);
  ((void (*)(id, SEL, double))objc_msgSend)(control, nativeMaxZoom, ceiling);
  cameraZoomLog("native photo zoom factors=%s", factors.description.UTF8String);
}

static BOOL viewfinderLogicalZoomAllowed(id self, SEL cmd) {
  if (originalViewfinderZoomAllowed(self, cmd)) return YES;
  id graph = ((id (*)(id, SEL))objc_msgSend)(self, nativeCurrentGraph);
  return usesLogicalPhotoZoom(graph);
}

static void reportLogicalMinimumZoom(id self, SEL cmd, id controller, double factor) {
  id graph = ((id (*)(id, SEL))objc_msgSend)(self, nativeCurrentGraph);
  if (nativeWidePoint && usesLogicalPhotoZoom(graph)) factor = 0.5;
  originalReportedMinimumZoom(self, cmd, controller, factor);
}

static void updateLogicalZoom(id self, SEL cmd, double factor, NSInteger interaction) {
  id graph = ((id (*)(id, SEL))objc_msgSend)(self, nativeCurrentGraph);
  BOOL logical = nativeWidePoint && usesLogicalPhotoZoom(graph);
  BOOL wasWide = objc_getAssociatedObject(self, &logicalUltraWideActive) != nil;
  BOOL wantsWide = logical && isfinite(factor) && factor >= 0.5 && factor < 1.0;
  if (wantsWide || (wasWide && logical)) {
    // Fig's single-lens device clamps to 1x. Keep that device and give the
    // native viewfinder's sub-1x ratio directly to the logical Camera2 bridge.
    pthread_mutex_lock(&rampLock);
    uint64_t opGen = ++activeOpGen;
    pthread_mutex_unlock(&rampLock);
    stopActiveRamp(nil, 0);
    double requested = wantsWide ? factor : 1.0;
    if (commitHardwareZoom(nil, requested, NULL, 0, opGen, 0, NULL) == ZoomSendOk) {
      objc_setAssociatedObject(self, &logicalUltraWideActive, wantsWide ? @YES : nil,
                               OBJC_ASSOCIATION_RETAIN_NONATOMIC);
      if (wantsWide) {
        ((void (*)(id, SEL, double))objc_msgSend)(self, nativeSetCachedZoom, factor);
        ((void (*)(id, SEL, double, BOOL))objc_msgSend)(self, nativeUpdateZoomUI, factor, NO);
        return;
      }
    }
  }
  if (wasWide && !logical)
    objc_setAssociatedObject(self, &logicalUltraWideActive, nil, OBJC_ASSOCIATION_RETAIN_NONATOMIC);
  originalNativeZoomGesture(self, cmd, factor, interaction);
}

static void installLogicalPhotoZoom(NSArray *devices) {
  if (originalConfigureZoomControl) return;
  for (NSDictionary *device in devices) {
    if (![device[@"uniqueName"] isEqual:@"Back Camera"] || ![device[@"iDroidStream"] isEqual:@5]) continue;
    double minimum = [device[@"iDroidCamera2LogicalZoomMin"] doubleValue];
    nativeWidePoint = isfinite(minimum) && minimum > 0 && minimum <= 0.75;
    nativeTelePoint = [device[@"iDroidCamera2OpticalTelephoto"] boolValue];
    break;
  }
  if (!nativeWidePoint && !nativeTelePoint) return;
  nativeZoomPoint = NSClassFromString(@"CAMZoomPoint");
  Class viewfinder = NSClassFromString(@"CAMViewfinderViewController");
  Class graph = NSClassFromString(@"CAMCaptureGraphConfiguration");
  Class control = NSClassFromString(@"CAMZoomControl");
  if (!nativeZoomPoint || !viewfinder || !graph || !control) return;
  nativeGraphMode = NSSelectorFromString(@"mode");
  nativeGraphDevice = NSSelectorFromString(@"device");
  nativeCurrentGraph = NSSelectorFromString(@"_currentGraphConfiguration");
  nativeZoomControl = NSSelectorFromString(@"_zoomControl");
  nativeBuildPoints = NSSelectorFromString(@"zoomPointsWithFactors:displayZoomFactors:customLensGroup:");
  nativeConfigureContinuous = NSSelectorFromString(
      @"configureForContinuousZoomWithZoomFactor:zoomPoints:createButtonForMaxZoomFactor:compactPlatterLayout:animated:");
  nativeMinZoom = NSSelectorFromString(@"setMinAvailableZoomFactor:");
  nativeMaxZoom = NSSelectorFromString(@"setMaxAvailableZoomFactor:");
  nativeZoomFactor = NSSelectorFromString(@"zoomFactor");
  Method configure = cameraMethod(viewfinder, NSSelectorFromString(
      @"_configureZoomControlForGraphConfiguration:animated:"), "v28@0:8@16B24");
  Method allowed = cameraMethod(viewfinder, NSSelectorFromString(@"_isZoomAllowedCurrently"), "B16@0:8");
  Method reported = cameraMethod(viewfinder, NSSelectorFromString(
      @"captureController:didOutputMinAvailableVideoZoomFactor:"), "v32@0:8@16d24");
  nativeSetCachedZoom = NSSelectorFromString(@"_setCachedVideoZoomFactor:");
  nativeUpdateZoomUI = NSSelectorFromString(@"_updateZoomUIWithZoomFactor:animated:");
  Method gesture = cameraMethod(viewfinder, NSSelectorFromString(
      @"_zoomControlDidChangeZoomFactor:interactionType:"), "v32@0:8d16q24");
  if (!configure || !allowed || !reported || !gesture ||
      !cameraMethod(object_getClass(nativeZoomPoint), nativeBuildPoints, "@40@0:8@16@24@32") ||
      !cameraMethod(viewfinder, nativeZoomControl, "@16@0:8") ||
      !cameraMethod(viewfinder, nativeSetCachedZoom, "v24@0:8d16") ||
      !cameraMethod(viewfinder, nativeUpdateZoomUI, "v28@0:8d16B24") ||
      !cameraMethod(viewfinder, nativeCurrentGraph, "@16@0:8") ||
      !cameraMethod(graph, nativeGraphMode, "q16@0:8") ||
      !cameraMethod(graph, nativeGraphDevice, "q16@0:8") ||
      !cameraMethod(control, nativeConfigureContinuous, "B44@0:8d16@24B32B36B40") ||
      !cameraMethod(control, nativeMinZoom, "v24@0:8d16") ||
      !cameraMethod(control, nativeMaxZoom, "v24@0:8d16") ||
      !cameraMethod(control, nativeZoomFactor, "d16@0:8")) return;
  originalConfigureZoomControl = (void *)method_setImplementation(configure, (IMP)configureLogicalPhotoZoom);
  originalViewfinderZoomAllowed = (void *)method_setImplementation(allowed, (IMP)viewfinderLogicalZoomAllowed);
  originalReportedMinimumZoom = (void *)method_setImplementation(reported, (IMP)reportLogicalMinimumZoom);
  originalNativeZoomGesture = (void *)method_setImplementation(gesture, (IMP)updateLogicalZoom);
  cameraZoomLog("native logical photo zoom installed wide=%d tele=%d", nativeWidePoint, nativeTelePoint);
}

__attribute__((constructor)) static void installCameraZoom(void) {
  @autoreleasepool {
    installShutterHook();
    installLiveStateHooks();
    installLivePersistenceHook();
    if (!liveStateQueue || !originalPersistStill) dispatch_async(dispatch_get_main_queue(), ^{
      installLiveStateHooks();
      installLivePersistenceHook();
    });
    installHardwareZoomForwarding();
    if (!hooksInstalled) {
      cameraZoomLog("camera-zoom forwarding deferred to main queue");
      dispatch_async(dispatch_get_main_queue(), ^{
        installHardwareZoomForwarding();
      });
    }
    Class capabilities = NSClassFromString(@"CAMCaptureCapabilities");
    Method method = capabilities == Nil
        ? NULL
        : class_getInstanceMethod(capabilities,
            NSSelectorFromString(@"superWideToWideZoomFactorForDevicePosition:"));
    NSDictionary *profile93 = [NSDictionary dictionaryWithContentsOfFile:
        @"/System/Library/PrivateFrameworks/CMCapture.framework/D93/AVCaptureSession.plist"];
    if (profile93) {
      installBackPhotoZoomLimit(capabilities, profile93[@"AVCaptureDevices"]);
      installLogicalPhotoZoom(profile93[@"AVCaptureDevices"]);
      if (method && !strcmp(method_getTypeEncoding(method), "d24@0:8q16")) {
        originalFactor = (void *)method_setImplementation(method, (IMP)probeWideFactor);
        cameraZoomLog("superWideToWide probe installed D93 devices=%lu",
                      (unsigned long)[profile93[@"AVCaptureDevices"] count]);
      }
      return;
    }
    NSDictionary *profile = [NSDictionary dictionaryWithContentsOfFile:
        @"/System/Library/PrivateFrameworks/CMCapture.framework/D27/AVCaptureSession.plist"];
    installLogicalPhotoZoom(profile[@"AVCaptureDevices"]);
    if (!method || strcmp(method_getTypeEncoding(method), "d24@0:8q16") ||
        !separateWideStream(profile[@"AVCaptureDevices"])) return;
    originalFactor = (void *)method_setImplementation(method, (IMP)wideFactor);
  }
}
