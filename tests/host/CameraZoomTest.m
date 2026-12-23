// SPDX-License-Identifier: GPL-3.0-or-later
#import "../../guest/camera/CameraZoom.m"
#import <Metal/Metal.h>
#include <assert.h>

static double reported;
static double factor(id self, SEL cmd, NSInteger position) {
  (void)self;
  (void)cmd;
  (void)position;
  return reported;
}

// Stand-in for the guest Metal device's archive factory. On the device,
// RgfxMetalDevice's newBinaryArchiveWithDescriptor:error: returns nil for the
// Mach-O-wrapped ShutterLiquid.metallib and an archive for a descriptor with no URL.
static id emptyArchiveToken;

@interface FakeMetalDevice : NSObject
@property (nonatomic, assign) NSInteger archiveCalls;
@end

@implementation FakeMetalDevice
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  self.archiveCalls++;
  if (descriptor.url != nil) {
    if (error) *error = [NSError errorWithDomain:@"fake.metal" code:1 userInfo:nil];
    return nil;
  }
  return emptyArchiveToken;
}
@end

int main(void) {
  @autoreleasepool {
    NSDictionary *wide = @{@"uniqueName": @"Back Camera", @"iDroidStream": @5};
    NSDictionary *dual = @{@"uniqueName": @"Back Dual Wide Camera"};
    NSDictionary *ultra = @{@"uniqueName": @"Back Ultra Wide Camera"};
    assert(!separateWideStream(nil));
    assert(!separateWideStream(@[ultra]));
    assert(!separateWideStream(@[@{@"uniqueName": @"Back Camera"}]));
    assert(!separateWideStream(@[wide, dual]));
    assert(separateWideStream(@[wide, ultra]));

    originalFactor = factor;
    reported = 2;
    double zoom = 1.3;
    for (int i = 0; i < 2; ++i) zoom *= wideFactor(nil, NULL, 0);
    assert(zoom == 1.3);
    assert(wideFactor(nil, NULL, 1) == 2);
    reported = 1.5;
    assert(wideFactor(nil, NULL, 0) == 1.5);

    emptyArchiveToken = [NSObject new];
    FakeMetalDevice *device = [FakeMetalDevice new];
    installArchiveHookOnDevice(device);

    MTLBinaryArchiveDescriptor *metallib = [MTLBinaryArchiveDescriptor new];
    metallib.url = [NSURL fileURLWithPath:
        @"/System/Library/PrivateFrameworks/CameraUI.framework/ShutterLiquid.metallib"];
    NSError *error = nil;
    id archive = [device newBinaryArchiveWithDescriptor:metallib error:&error];
    assert(archive == emptyArchiveToken);
    assert(error == nil);
    assert(device.archiveCalls == 2);

    MTLBinaryArchiveDescriptor *other = [MTLBinaryArchiveDescriptor new];
    other.url = [NSURL fileURLWithPath:@"/tmp/not-an-archive.txt"];
    error = nil;
    assert([device newBinaryArchiveWithDescriptor:other error:&error] == nil);
    assert(error != nil);

    MTLBinaryArchiveDescriptor *empty = [MTLBinaryArchiveDescriptor new];
    assert([device newBinaryArchiveWithDescriptor:empty error:NULL] == emptyArchiveToken);
  }
  return 0;
}