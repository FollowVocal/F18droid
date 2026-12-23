// SPDX-License-Identifier: GPL-3.0-or-later
// Offline check of Camera.app's initialization dependency on CameraUI's archive factory:
// the injected dylib's constructor hooks CAMLiquidShutterRenderer, its initializer installs
// the device archive hook before CameraUI's archive load, and a nil device stays harmless.
#import "../../guest/camera/CameraZoom.m"
#import <Metal/Metal.h>
#include <assert.h>
#include <stdio.h>

static id emptyArchiveToken;
static char logPath[4096];

@interface FakeMetalDevice : NSObject
@end

@implementation FakeMetalDevice
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  if (descriptor.url != nil) {
    if (error) *error = [NSError errorWithDomain:@"fake.metal" code:1 userInfo:nil];
    return nil;
  }
  return emptyArchiveToken;
}
@end

// Named like CameraUI's class so the constructor's NSClassFromString finds it.
@interface CAMLiquidShutterRenderer : NSObject
@property (nonatomic, strong) id archive;
@end

@implementation CAMLiquidShutterRenderer
- (instancetype)initWithDevice:(id)device
                  commandQueue:(id)commandQueue
                   pixelFormat:(NSUInteger)pixelFormat {
  (void)commandQueue;
  (void)pixelFormat;
  self = [super init];
  if (self) {
    MTLBinaryArchiveDescriptor *descriptor = [MTLBinaryArchiveDescriptor new];
    descriptor.url = [NSURL fileURLWithPath:
        @"/System/Library/PrivateFrameworks/CameraUI.framework/ShutterLiquid.metallib"];
    NSError *error = nil;
    _archive = [device newBinaryArchiveWithDescriptor:descriptor error:&error];
  }
  return self;
}
@end

int main(void) {
  @autoreleasepool {
    snprintf(logPath, sizeof logPath, "/tmp/idroid-camera-zoom-test-%d.log", getpid());
    freopen(logPath, "w", stderr);
    emptyArchiveToken = [NSObject new];
    CAMLiquidShutterRenderer *renderer =
        [[CAMLiquidShutterRenderer alloc] initWithDevice:[FakeMetalDevice new]
                                            commandQueue:nil
                                             pixelFormat:0x50];
    assert(renderer.archive == emptyArchiveToken);
    fflush(stderr);

    // A nil device must still reach the initializer without installing a hook or crashing.
    CAMLiquidShutterRenderer *nilDevice =
        [[CAMLiquidShutterRenderer alloc] initWithDevice:nil commandQueue:nil pixelFormat:0x50];
    assert(nilDevice.archive == nil);

    FILE *f = fopen(logPath, "r");
    assert(f != NULL);
    char line[256] = {0};
    int found = 0;
    while (fgets(line, sizeof line, f) != NULL) {
      if (strstr(line, "idroid-camera-zoom: ShutterLiquid.metallib rejected by Metal; "
                       "using empty archive") != NULL) {
        found = 1;
        break;
      }
    }
    fclose(f);
    assert(found == 1);
    remove(logPath);
  }
  return 0;
}
