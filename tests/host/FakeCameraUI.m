// SPDX-License-Identifier: GPL-3.0-or-later
#import "FakeCameraUI.h"
#import <Metal/Metal.h>
#include <stdio.h>

@interface NSObject (FakeCameraUIDeviceArchive)
- (id)newBinaryArchiveWithDescriptor:(id)descriptor error:(NSError **)error;
@end

static int initializerCalls = 0;

@implementation CAMLiquidShutterRenderer
- (instancetype)initWithDevice:(id)device
                  commandQueue:(id)commandQueue
                   pixelFormat:(NSUInteger)pixelFormat {
  (void)commandQueue;
  (void)pixelFormat;
  self = [super init];
  if (self) {
    initializerCalls++;
    fprintf(stderr, "FakeCameraUI: initializer entered call=%d\n", initializerCalls);
    MTLBinaryArchiveDescriptor *descriptor = [MTLBinaryArchiveDescriptor new];
    descriptor.url = [NSURL fileURLWithPath:
        @"/System/Library/PrivateFrameworks/CameraUI.framework/ShutterLiquid.metallib"];
    NSError *error = nil;
    _archive = [device newBinaryArchiveWithDescriptor:descriptor error:&error];
    fprintf(stderr, "FakeCameraUI: initializer done archive=%s error=%s\n",
            _archive != nil ? "non-nil" : "nil", error != nil ? "set" : "nil");
  }
  return self;
}
@end

int FakeCameraUIInitializerCallCount(void) {
  return initializerCalls;
}
