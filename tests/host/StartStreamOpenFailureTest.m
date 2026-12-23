// SPDX-License-Identifier: GPL-3.0-or-later
// StartStreamOpenFailureTest: start_stream logs an empty-output rejection and an
// open() failure (path, fd, errno) without changing the -12780 return.
#import <Foundation/Foundation.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include "../../guest/camera/provider.m"

static struct StreamState state;

static void capture_stderr(const char *path) {
  if (!freopen(path, "w", stderr)) { perror("freopen"); exit(2); }
}
static char *read_captured(const char *path) {
  static char buf[131072];
  fflush(stderr);
  FILE *f = fopen(path, "r");
  assert(f);
  size_t n = fread(buf, 1, sizeof(buf) - 1, f);
  buf[n] = '\0';
  fclose(f);
  return buf;
}
static void assert_log_contains(const char *path, const char *needle) {
  const char *log = read_captured(path);
  if (!strstr(log, needle)) {
    fprintf(stdout, "missing log: %s\n--- log ---\n%s\n", needle, log);
    assert(0);
  }
}

void *CMBaseObjectGetDerivedStorage(CFTypeRef stream) {
  (void)stream;
  return &state;
}
const void *FigCaptureDeviceGetClassID(void) { abort(); }
const void *FigCaptureStreamGetClassID(void) { abort(); }
int CMDerivedObjectCreate(CFAllocatorRef a, const void *b, const void *c, CFTypeRef *d) {
  (void)a; (void)b; (void)c; (void)d;
  abort();
}
void registerVideoEncoder(OSType codec, NSString *identifier) {
  (void)codec; (void)identifier;
}
bool cameraEncoderStarting(void) { return false; }

static void init_state(void) {
  if (state.lockInit) {
    pthread_mutex_destroy(&state.lock);
    pthread_cond_destroy(&state.done);
    memset(&state, 0, sizeof(state));
  }
  pthread_mutex_init(&state.lock, NULL);
  pthread_cond_init(&state.done, NULL);
  state.lockInit = true;
  state.device = "/dev/idroid-camera-101-missing";
}

static void install_outputs(void) {
  NSDictionary *poolAttrs = @{(id)kCVPixelBufferWidthKey: @(64),
                              (id)kCVPixelBufferHeightKey: @(48),
                              (id)kCVPixelBufferPixelFormatTypeKey:
                                  @(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange)};
  CVPixelBufferPoolRef pool = NULL;
  assert(!CVPixelBufferPoolCreate(NULL, NULL, (CFDictionaryRef)poolAttrs, &pool));
  FrameHandler handler = ^(CVPixelBufferRef image, CMTime pts) { (void)image; (void)pts; };
  state.properties = [@{
    @"VideoOutputsEnabled": @{@"PrimaryScaler": @YES},
    @"VideoOutputHandlers": @{@"PrimaryScaler": @{@"PixelBufferHandler": [handler copy]}},
    @"VideoOutputConfigurations": @{@"PrimaryScaler": @{@"BufferPool": (id)pool}}
  } mutableCopy];
  CVPixelBufferPoolRelease(pool);
}

int main(void) {
  @autoreleasepool {
    const char *log = "/tmp/r117-camera101-start-stream.log";
    capture_stderr(log);

    init_state();
    int err = start_stream(CFSTR("empty"));
    assert(err == -12780);
    assert_log_contains(log, "camera-diag: start enter stream=");
    assert_log_contains(log, "device=/dev/idroid-camera-101-missing");
    assert_log_contains(log, "camera-diag: start outputs=0 handlers=0 pixel_handler=no still=no");
    assert_log_contains(log, "camera-diag: start exit status=-12780 reason=no_outputs");

    init_state();
    install_outputs();
    err = start_stream(CFSTR("open-fail"));
    assert(err == -12780);
    assert_log_contains(log, "camera-diag: start outputs=1 handlers=1 pixel_handler=yes still=no");
    assert_log_contains(log, "camera-diag: start open path=/dev/idroid-camera-101-missing fd=-1 errno=");
    assert_log_contains(log, "camera-provider open: No such file or directory");
    assert_log_contains(log, "camera-diag: start exit status=-12780 reason=open_failed errno=");
    puts("StartStreamOpenFailureTest: PASS");
  }
  return 0;
}
