// SPDX-License-Identifier: GPL-3.0-or-later
#import <Foundation/Foundation.h>
#import <objc/runtime.h>
#include <stdio.h>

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

// CameraUI on 22G100 (-[CAMLiquidShutterRenderer initWithDevice:commandQueue:pixelFormat:])
// loads ShutterLiquid.metallib as an MTLBinaryArchive. That file is a Mach-O-wrapped metallib,
// which the guest Metal bundle's binary archive reader does not recognize and answers nil for.
// CameraUI does not handle that nil: it puts the archive into +[NSArray arrayWithObjects:count:],
// which throws NSInvalidArgumentException. For a descriptor with no URL the same device returns
// an empty archive, and CameraUI's own pipeline fallback then drops binaryArchives and compiles
// from the default library. Translate a rejected .metallib URL into that empty archive; other
// archive requests keep the device's answer unchanged.
static id (*originalNewArchive)(id, SEL, id, NSError **);
static id newArchiveFallback(id self, SEL cmd, id descriptor, NSError **error) {
  id archive = originalNewArchive(self, cmd, descriptor, error);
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
  id fallback = originalNewArchive(self, cmd, emptyDescriptor, error);
  if (fallback != nil) {
    if (error != NULL) *error = nil;
    fprintf(stderr, "idroid-camera-zoom: %s rejected by Metal; using empty archive\n",
            url.lastPathComponent.UTF8String ?: "metallib");
    fflush(stderr);
  }
  return fallback;
}

static BOOL archiveHookInstalled = NO;
static void installArchiveHookOnDevice(id device) {
  if (archiveHookInstalled || device == nil) return;
  Class deviceClass = object_getClass(device);
  Method method = class_getInstanceMethod(
      deviceClass, NSSelectorFromString(@"newBinaryArchiveWithDescriptor:error:"));
  if (method == NULL) return;
  originalNewArchive = (void *)method_setImplementation(method, (IMP)newArchiveFallback);
  archiveHookInstalled = YES;
}

// The Metal device exists only after CameraUI has created it. Hook CameraUI's shutter renderer
// initializer (loaded with Camera.app) to install the device hook just before the archive load.
static IMP originalShutterInit;
static id shutterInitShim(id self, SEL cmd, id device, id commandQueue, NSUInteger pixelFormat) {
  installArchiveHookOnDevice(device);
  return ((id (*)(id, SEL, id, id, NSUInteger))originalShutterInit)(
      self, cmd, device, commandQueue, pixelFormat);
}

static void installShutterHook(void) {
  Class cameraUI = NSClassFromString(@"CAMLiquidShutterRenderer");
  if (cameraUI == Nil) return;
  Method method = class_getInstanceMethod(
      cameraUI, NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:"));
  if (method == NULL) return;
  originalShutterInit = (void *)method_setImplementation(method, (IMP)shutterInitShim);
}

__attribute__((constructor)) static void installCameraZoom(void) {
  @autoreleasepool {
    installShutterHook();
    Method method = class_getInstanceMethod(NSClassFromString(@"CAMCaptureCapabilities"),
        NSSelectorFromString(@"superWideToWideZoomFactorForDevicePosition:"));
    if (!method || strcmp(method_getTypeEncoding(method), "d24@0:8q16")) return;
    NSDictionary *profile = [NSDictionary dictionaryWithContentsOfFile:
        @"/System/Library/PrivateFrameworks/CMCapture.framework/D27/AVCaptureSession.plist"];
    if (!separateWideStream(profile[@"AVCaptureDevices"])) return;
    originalFactor = (void *)method_setImplementation(method, (IMP)wideFactor);
  }
}
