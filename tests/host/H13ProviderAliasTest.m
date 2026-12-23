// SPDX-License-Identifier: GPL-3.0-or-later
// H13ProviderAliasTest: dlopen a host-built H13ISP.mediacapture with the same install
// name as the Guest provider, resolve both exported entry points and verify that the
// H13 alias forwards the (allocator, deviceID, out) ABI exactly like the original.
// This is a host mock of CMDerivedObjectCreate, not a real Guest test.
#import <Foundation/Foundation.h>
#include <assert.h>
#include <dlfcn.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef int (*ISPCreateFn)(CFAllocatorRef, CFTypeRef, CFTypeRef *);

static CFArrayRef fakeDeviceStorage = NULL;
static int fakeCreateCalls = 0;
static int fakeFailStreamCreate = 0;
static void *fakeTokens[8];
static void *fakeStates[8];
static int fakeTokenCount = 0;

// Resolved by the dlopened provider dylib from this executable (same symbols marked -U
// in the provider build).
void *FakeCMBaseObjectGetDerivedStorage(CFTypeRef obj) {
  if (obj) {
    for (int i = 0; i < fakeTokenCount; ++i)
      if (fakeTokens[i] == (void *)obj) return fakeStates[i];
  }
  return &fakeDeviceStorage;
}
const void *FakeFigCaptureDeviceGetClassID(void) { return (const void *)1; }
const void *FakeFigCaptureStreamGetClassID(void) { return (const void *)2; }
int FakeCMDerivedObjectCreate(CFAllocatorRef alloc, const void *table, const void *classID,
                          CFTypeRef *out) {
  (void)alloc;
  (void)classID;
  // provider.m's stream_table and dev_table are private; distinguish by stream first:
  // the provider calls stream create before device create.
  (void)table;
  if (fakeFailStreamCreate) return -12799;
  fakeCreateCalls++;
  assert(fakeCreateCalls <= 2);
  CFStringRef token = CFStringCreateWithFormat(NULL, NULL, CFSTR("fake-%d"), fakeCreateCalls);
  assert(token);
  assert(fakeTokenCount < 8);
  void *state = calloc(1, 4096);
  assert(state);
  fakeTokens[fakeTokenCount] = (void *)token;
  fakeStates[fakeTokenCount] = state;
  fakeTokenCount++;
  *out = (CFTypeRef)token;
  return 0;
}
void registerVideoEncoder(OSType codec, NSString *identifier) {
  (void)codec;
  (void)identifier;
}
bool cameraEncoderStarting(void) { return false; }

static void reset_fake(void) {
  if (fakeDeviceStorage) {
    CFRelease(fakeDeviceStorage);
    fakeDeviceStorage = NULL;
  }
  for (int i = 0; i < fakeTokenCount; ++i) {
    CFRelease((CFTypeRef)fakeTokens[i]);
    free(fakeStates[i]);
  }
  memset(fakeTokens, 0, sizeof(fakeTokens));
  memset(fakeStates, 0, sizeof(fakeStates));
  fakeTokenCount = 0;
  fakeCreateCalls = 0;
  fakeFailStreamCreate = 0;
}

int main(int argc, char **argv) {
  @autoreleasepool {
    if (argc != 2) {
      fprintf(stderr, "usage: %s /path/to/H13ISP.mediacapture\n", argv[0]);
      return 2;
    }
    void *h = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!h) {
      fprintf(stderr, "dlopen failed: %s\n", dlerror());
      return 1;
    }
    ISPCreateFn legacy = (ISPCreateFn)dlsym(h, "ISPCaptureDeviceCreate");
    ISPCreateFn h13 = (ISPCreateFn)dlsym(h, "H13ISPCaptureDeviceCreate");
    if (!legacy || !h13) {
      fprintf(stderr, "dlsym failed: legacy=%p h13=%p\n", (void *)legacy, (void *)h13);
      return 1;
    }
    if (dlsym(h, "H16ISPCaptureDeviceCreate") != NULL) {
      fprintf(stderr, "unexpected H16 export\n");
      return 1;
    }

    // Missing profile: both entries return the same error and leave *out untouched.
    CFTypeRef out = (CFTypeRef)0x1;
    int legacyErr = legacy(kCFAllocatorDefault, NULL, &out);
    CFTypeRef out2 = (CFTypeRef)0x1;
    int h13Err = h13(kCFAllocatorDefault, NULL, &out2);
    if (legacyErr == 0 || h13Err != legacyErr || out != (CFTypeRef)0x1 ||
        out2 != (CFTypeRef)0x1) {
      fprintf(stderr, "missing profile mismatch: legacy=%d h13=%d\n", legacyErr, h13Err);
      return 1;
    }

    // Valid profile: both entries reach CMDerivedObjectCreate and return 0.
    const char *profile = getenv("F18DROID_H13_TEST_PROFILE");
    if (!profile || !*profile) {
      fprintf(stderr, "F18DROID_H13_TEST_PROFILE not set\n");
      return 2;
    }
    NSMutableDictionary *d = [NSMutableDictionary dictionary];
    d[@"uniqueName"] = @"Back Camera";
    d[@"iDroidStream"] = @5;
    d[@"iDroidPortType"] = @"PortTypeBack";
    d[@"MultiStream"] = @{@"FigCaptureStreamFormats": @{
        @"f0": @{@"SensorWidth": @1440, @"SensorHeight": @1080}}};
    NSDictionary *root = @{@"AVCaptureDevices": @[d]};
    if (![root writeToFile:[NSString stringWithUTF8String:profile] atomically:YES]) {
      fprintf(stderr, "cannot write profile\n");
      return 2;
    }
    reset_fake();
    CFTypeRef dev = NULL;
    int e1 = legacy(kCFAllocatorDefault, NULL, &dev);
    if (e1 != 0 || !dev) {
      fprintf(stderr, "legacy valid profile failed: %d dev=%p\n", e1, dev);
      return 1;
    }
    if (dev) CFRelease(dev);
    reset_fake();
    CFTypeRef dev2 = NULL;
    int e2 = h13(kCFAllocatorDefault, NULL, &dev2);
    if (e2 != 0 || !dev2) {
      fprintf(stderr, "h13 valid profile failed: %d dev=%p\n", e2, dev2);
      return 1;
    }
    if (dev2) CFRelease(dev2);
    reset_fake();

    // Error propagation through the H13 alias.
    fakeFailStreamCreate = 1;
    CFTypeRef dev3 = NULL;
    int e3 = h13(kCFAllocatorDefault, NULL, &dev3);
    if (e3 == 0) {
      fprintf(stderr, "h13 did not propagate stream create error\n");
      return 1;
    }
    reset_fake();

    dlclose(h);
    puts("H13ProviderAliasTest: PASS (host mock)");
  }
  return 0;
}