// SPDX-License-Identifier: GPL-3.0-or-later
// Test C: an incompatible Objective-C method signature must reject the shutter hook.
#import "../../guest/camera/CameraZoom.m"
#include <assert.h>
#include <stdio.h>

static int originalInitCalls = 0;

@interface CAMLiquidShutterRenderer : NSObject
@property (nonatomic, assign) BOOL originalRan;
@end

@implementation CAMLiquidShutterRenderer
// Deliberately wrong pixelFormat ABI (int instead of NSUInteger) with the real selector.
- (instancetype)initWithDevice:(id)device
                  commandQueue:(id)commandQueue
                   pixelFormat:(int)pixelFormat {
  (void)device;
  (void)commandQueue;
  (void)pixelFormat;
  originalInitCalls++;
  self = [super init];
  if (self) _originalRan = YES;
  return self;
}
@end

int main(void) {
  @autoreleasepool {
    Class cls = NSClassFromString(@"CAMLiquidShutterRenderer");
    SEL sel = NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:");
    Method method = findDirectInstanceMethod(cls, sel);
    assert(cls != Nil && method != NULL);
    const char *actualEncoding = method_getTypeEncoding(method);
    IMP originalIMP = method_getImplementation(method);
    assert(actualEncoding != NULL);
    assert(strcmp(actualEncoding, kExpectedShutterInitEncoding) != 0);
    assert(shutterHookState == ShutterHookFailed);
    assert(shutterHookInstallCount == 0);
    assert(__atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE) == NULL);
    assert(method_getImplementation(method) == originalIMP);
    assert(originalIMP != (IMP)shutterInitShim);
    assert(shutterHookLastError[0] != '\0');
    assert(strstr(shutterHookLastError, actualEncoding) != NULL);

    for (int i = 0; i < 100; ++i) assert(installShutterHook() == NO);
    assert(shutterHookState == ShutterHookFailed);
    assert(shutterHookInstallCount == 0);
    assert(method_getImplementation(method) == originalIMP);
    assert(__atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE) == NULL);

    CAMLiquidShutterRenderer *renderer = [[CAMLiquidShutterRenderer alloc]
        initWithDevice:nil commandQueue:nil pixelFormat:0x50];
    assert(renderer.originalRan && originalInitCalls == 1);
    printf("Test C PASS: hook_rejected=YES original_imp_unchanged=YES error_recorded=YES "
           "actual_encoding=%s\n", actualEncoding);
  }
  return 0;
}
