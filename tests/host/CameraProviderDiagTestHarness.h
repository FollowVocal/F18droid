// SPDX-License-Identifier: GPL-3.0-or-later
// Offline host harness for the R117-CAMERA-10.1 ISP provider diagnostics.
// Compiles provider.m directly with a deterministic fake CMBaseObject factory and
// an overrideable profile path. This is a host mock, not a real Guest test.
#pragma once
#import <Foundation/Foundation.h>
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define MAX_FAKE_STREAMS 8
static struct StreamState *fakeStreamStates[MAX_FAKE_STREAMS];
static void *fakeStreamTokens[MAX_FAKE_STREAMS];
static int fakeStreamCount = 0;
static CFArrayRef fakeDeviceStorage = NULL;
static int fakeCreateCalls = 0;
static int fakeFailStreamCreate = 0;

#include "../../guest/camera/provider.m"

void *CMBaseObjectGetDerivedStorage(CFTypeRef obj) {
  for (int i = 0; i < fakeStreamCount; ++i) {
    if (fakeStreamTokens[i] == (void *)obj) return fakeStreamStates[i];
  }
  return &fakeDeviceStorage;
}

const void *FigCaptureDeviceGetClassID(void) { return (const void *)1; }
const void *FigCaptureStreamGetClassID(void) { return (const void *)2; }

int CMDerivedObjectCreate(CFAllocatorRef alloc, const void *table, const void *classID,
                          CFTypeRef *out) {
  (void)alloc;
  (void)classID;
  fakeCreateCalls++;
  if (table == &stream_table) {
    if (fakeFailStreamCreate) return -12799;
    assert(fakeStreamCount < MAX_FAKE_STREAMS);
    int idx = fakeStreamCount++;
    struct StreamState *state = calloc(1, sizeof(*state));
    assert(state);
    fakeStreamStates[idx] = state;
    CFStringRef token = CFStringCreateWithFormat(NULL, NULL, CFSTR("fake-stream-%d"), idx);
    assert(token);
    fakeStreamTokens[idx] = (void *)token;
    *out = (CFTypeRef)token;
    return 0;
  }
  if (table == &dev_table) {
    CFStringRef token = CFStringCreateWithFormat(NULL, NULL, CFSTR("fake-device"));
    assert(token);
    *out = (CFTypeRef)token;
    return 0;
  }
  return -12799;
}

void registerVideoEncoder(OSType codec, NSString *identifier) {
  (void)codec;
  (void)identifier;
}
bool cameraEncoderStarting(void) { return false; }

static void fake_reset(void) {
  for (int i = 0; i < fakeStreamCount; ++i) {
    CFRelease((CFTypeRef)fakeStreamTokens[i]);
    free(fakeStreamStates[i]);
  }
  memset(fakeStreamStates, 0, sizeof(fakeStreamStates));
  memset(fakeStreamTokens, 0, sizeof(fakeStreamTokens));
  fakeStreamCount = 0;
  fakeDeviceStorage = NULL;
  fakeCreateCalls = 0;
  fakeFailStreamCreate = 0;
}

static void capture_stderr(const char *path) {
  if (!freopen(path, "w", stderr)) {
    perror("freopen");
    exit(2);
  }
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

static NSDictionary *diag_device(NSString *name, int kind, NSString *port) {
  NSMutableDictionary *d = [NSMutableDictionary dictionary];
  d[@"uniqueName"] = name;
  d[@"iDroidStream"] = @(kind);
  if (port) d[@"iDroidPortType"] = port;
  d[@"MultiStream"] = @{@"FigCaptureStreamFormats": @{
    @"f0": @{@"SensorWidth": @1440, @"SensorHeight": @1080}}};
  return d;
}

static void write_profile(const char *path, NSArray *devices) {
  NSDictionary *root = @{@"AVCaptureDevices": devices};
  assert([root writeToFile:[NSString stringWithUTF8String:path] atomically:YES]);
}
