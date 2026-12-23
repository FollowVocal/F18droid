// SPDX-License-Identifier: GPL-3.0-or-later
// Test H: CameraZoom is injected as its own dylib before main; FakeCameraUI is dlopen'd later.
// The dlopen interposer in CameraZoom must install the hook before the FakeCameraUI initializer runs.
#import <Foundation/Foundation.h>
#import <objc/runtime.h>
#import <Metal/Metal.h>
#include <assert.h>
#include <dlfcn.h>
#include <mach-o/dyld.h>
#include <stdio.h>
#include <string.h>

static id emptyArchiveToken;

@interface FakeMetalDevice : NSObject
@end
@implementation FakeMetalDevice
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  NSURL *url = [descriptor respondsToSelector:@selector(url)]
      ? [descriptor valueForKey:@"url"] : nil;
  if (url != nil) {
    if (error) *error = [NSError errorWithDomain:@"fake.metal.order" code:1 userInfo:nil];
    return nil;
  }
  return emptyArchiveToken;
}
@end

int main(int argc, char **argv) {
  @autoreleasepool {
    assert(argc == 2);
    int cameraZoomLoaded = 0;
    for (uint32_t i = 0; i < _dyld_image_count(); ++i) {
      const char *name = _dyld_get_image_name(i);
      if (name != NULL && strstr(name, "idroid-camera-zoom-host.dylib") != NULL) {
        cameraZoomLoaded = 1;
      }
    }
    assert(cameraZoomLoaded == 1);
    assert(NSClassFromString(@"CAMLiquidShutterRenderer") == Nil);
    printf("Test H step 1: injected CameraZoom dylib loaded before main; CameraUI class absent\n");

    void *handle = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (handle == NULL) {
      fprintf(stderr, "dlopen failed: %s\n", dlerror());
      return 1;
    }
    Class cls = NSClassFromString(@"CAMLiquidShutterRenderer");
    assert(cls != Nil);
    SEL sel = NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:");
    Method method = class_getInstanceMethod(cls, sel);
    assert(method != NULL);
    printf("Test H step 2: FakeCameraUI image loaded after CameraZoom\n");

    emptyArchiveToken = [NSObject new];
    id (*initFn)(id, SEL, id, id, NSUInteger) = (void *)method_getImplementation(method);
    id renderer = initFn([cls alloc], sel, [FakeMetalDevice new], nil, 0x50);
    assert(renderer != nil);
    id archive = [renderer valueForKey:@"archive"];
    assert(archive == emptyArchiveToken);
    printf("Test H PASS: camera_zoom_loaded_first=YES camera_ui_loaded_later=YES "
           "archive_fallback_installed_before_initializer=YES\n");
  }
  return 0;
}
