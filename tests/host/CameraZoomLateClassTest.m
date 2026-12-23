// SPDX-License-Identifier: GPL-3.0-or-later
// Test D: CameraZoom.dylib is linked and loaded before main; FakeCameraUI is dlopen'd later.
// The dlopen interposer must install the shutter hook after real dlopen returns and before
// FakeCameraUI's initializer is invoked.
#import <Foundation/Foundation.h>
#import <Metal/Metal.h>
#import <objc/runtime.h>
#include <assert.h>
#include <dlfcn.h>
#include <stdio.h>

static id emptyArchiveToken;

@interface FakeMetalDevice : NSObject
@end
@implementation FakeMetalDevice
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  NSURL *url = [descriptor respondsToSelector:@selector(url)]
      ? [descriptor valueForKey:@"url"] : nil;
  if (url != nil) {
    if (error) *error = [NSError errorWithDomain:@"fake.metal.late" code:1 userInfo:nil];
    return nil;
  }
  return emptyArchiveToken;
}
@end

int main(int argc, char **argv) {
  @autoreleasepool {
    assert(argc == 2);
    assert(NSClassFromString(@"CAMLiquidShutterRenderer") == Nil);
    printf("Test D step 1: CameraZoom dylib loaded before main, CameraUI class absent\n");

    void *handle = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (handle == NULL) {
      fprintf(stderr, "dlopen failed: %s\n", dlerror());
      return 1;
    }
    Class cls = NSClassFromString(@"CAMLiquidShutterRenderer");
    assert(cls != Nil);
    printf("Test D step 2: FakeCameraUI image loaded, class registered\n");

    SEL sel = NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:");
    Method method = class_getInstanceMethod(cls, sel);
    assert(method != NULL);

    emptyArchiveToken = [NSObject new];
    id (*initFn)(id, SEL, id, id, NSUInteger) = (void *)method_getImplementation(method);
    id renderer = initFn([cls alloc], sel, [FakeMetalDevice new], nil, 0x50);
    assert(renderer != nil);
    id archive = [renderer valueForKey:@"archive"];
    assert(archive == emptyArchiveToken);
    int (*initializerCallCount)(void) = (void *)dlsym(handle, "FakeCameraUIInitializerCallCount");
    assert(initializerCallCount != NULL);
    assert(initializerCallCount() == 1);
    printf("Test D PASS: late_class_hook_installed=YES hook_before_initializer=YES archive_fallback=YES\n");
  }
  return 0;
}
