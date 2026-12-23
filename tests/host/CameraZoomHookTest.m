// SPDX-License-Identifier: GPL-3.0-or-later
// Tests A, B, E and G for CameraZoom's hardened runtime hooks.
#import "../../guest/camera/CameraZoom.m"
#import <Metal/Metal.h>
#include <assert.h>
#include <stdio.h>

static id emptyArchiveTokenA;
static id emptyArchiveTokenB;
static int originalInitCalls = 0;
static int initDepth = 0;
static int maxInitDepth = 0;

@interface FakeMetalDeviceA : NSObject
@property (nonatomic, assign) NSInteger archiveCalls;
@end

@implementation FakeMetalDeviceA
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  self.archiveCalls++;
  NSURL *url = [descriptor respondsToSelector:@selector(url)]
      ? [descriptor valueForKey:@"url"] : nil;
  if (url != nil) {
    if (error) *error = [NSError errorWithDomain:@"fake.metal.A" code:1 userInfo:nil];
    return nil;
  }
  return emptyArchiveTokenA;
}
@end

@interface FakeMetalDeviceB : NSObject
@property (nonatomic, assign) NSInteger archiveCalls;
@end

@implementation FakeMetalDeviceB
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  self.archiveCalls++;
  NSURL *url = [descriptor respondsToSelector:@selector(url)]
      ? [descriptor valueForKey:@"url"] : nil;
  if (url != nil) {
    if (error) *error = [NSError errorWithDomain:@"fake.metal.B" code:2 userInfo:nil];
    return nil;
  }
  return emptyArchiveTokenB;
}
@end

@interface FakeMetalDeviceChild : FakeMetalDeviceA
@end
@implementation FakeMetalDeviceChild
@end

@interface FakeMetalDeviceOriginalSuccess : NSObject
@property (nonatomic, assign) NSInteger archiveCalls;
@end
@implementation FakeMetalDeviceOriginalSuccess
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  (void)descriptor;
  self.archiveCalls++;
  if (error) *error = [NSError errorWithDomain:@"fake.metal.success" code:9 userInfo:nil];
  return emptyArchiveTokenB;
}
@end

@interface CAMLiquidShutterRenderer : NSObject
@property (nonatomic, assign) BOOL originalRan;
@end
@implementation CAMLiquidShutterRenderer
- (instancetype)initWithDevice:(id)device
                  commandQueue:(id)commandQueue
                   pixelFormat:(NSUInteger)pixelFormat {
  (void)device;
  (void)commandQueue;
  (void)pixelFormat;
  initDepth++;
  if (initDepth > maxInitDepth) maxInitDepth = initDepth;
  originalInitCalls++;
  self = [super init];
  if (self) _originalRan = YES;
  initDepth--;
  return self;
}
@end

static Method directShutterMethod(void) {
  return findDirectInstanceMethod(NSClassFromString(@"CAMLiquidShutterRenderer"),
      NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:"));
}

static void testA(void) {
  assert(shutterHookState == ShutterHookInstalled);
  assert(shutterHookInstallCount == 1);
  IMP savedOriginal = __atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE);
  assert(savedOriginal != NULL);
  Method method = directShutterMethod();
  assert(method != NULL);
  assert(method_getImplementation(method) == (IMP)shutterInitShim);
  for (int i = 0; i < 100; ++i) assert(installShutterHook() == YES);
  assert(shutterHookState == ShutterHookInstalled);
  assert(shutterHookInstallCount == 1);
  assert(__atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE) == savedOriginal);
  assert(method_getImplementation(method) == (IMP)shutterInitShim);
  for (int i = 0; i < 5; ++i) {
    CAMLiquidShutterRenderer *renderer = [[CAMLiquidShutterRenderer alloc]
        initWithDevice:nil commandQueue:nil pixelFormat:0x50];
    assert(renderer.originalRan);
  }
  assert(originalInitCalls == 5);
  assert(maxInitDepth == 1);
  printf("Test A PASS: repeated_calls=100 install_count=1 original_imp=%p no_recursion=YES\n",
         (void *)savedOriginal);
}

static void testB(void) {
  IMP savedOriginal = __atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE);
  Method method = directShutterMethod();
  assert(savedOriginal != NULL);
  assert(method_getImplementation(method) == (IMP)shutterInitShim);
  int before = originalInitCalls;
  CAMLiquidShutterRenderer *renderer = [[CAMLiquidShutterRenderer alloc]
      initWithDevice:nil commandQueue:nil pixelFormat:0x50];
  assert(renderer != nil);
  assert(renderer.originalRan);
  assert(originalInitCalls == before + 1);
  assert(method_getImplementation(method) == (IMP)shutterInitShim);
  assert(__atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE) == savedOriginal);
  printf("Test B PASS: original_called=YES original_imp_preserved=YES shim_delegates=YES\n");
}

static void testE(void) {
  SEL selector = NSSelectorFromString(@"newBinaryArchiveWithDescriptor:error:");
  FakeMetalDeviceA *deviceA = [FakeMetalDeviceA new];
  FakeMetalDeviceB *deviceB = [FakeMetalDeviceB new];
  Class classA = [FakeMetalDeviceA class];
  Class classB = [FakeMetalDeviceB class];
  IMP originalA = class_getMethodImplementation(classA, selector);
  IMP originalB = class_getMethodImplementation(classB, selector);
  assert(originalA != NULL && originalB != NULL && originalA != originalB);
  assert(installArchiveHookOnDevice(deviceA) == YES);
  assert(installArchiveHookOnDevice(deviceB) == YES);
  ArchiveHookRecord *recordA = findArchiveHookRecordLocked(classA);
  ArchiveHookRecord *recordB = findArchiveHookRecordLocked(classB);
  assert(recordA != NULL && recordA->state == ArchiveHookInstalled);
  assert(recordB != NULL && recordB->state == ArchiveHookInstalled);
  assert(recordA->originalIMP == originalA);
  assert(recordB->originalIMP == originalB);
  assert(recordA->originalIMP != recordB->originalIMP);
  assert(class_getMethodImplementation(classA, selector) == (IMP)newArchiveFallback);
  assert(class_getMethodImplementation(classB, selector) == (IMP)newArchiveFallback);
  size_t countBeforeRepeat = archiveHookRecordCount;
  assert(installArchiveHookOnDevice(deviceA) == YES);
  assert(archiveHookRecordCount == countBeforeRepeat);
  assert(recordA->originalIMP == originalA);

  emptyArchiveTokenA = [NSObject new];
  emptyArchiveTokenB = [NSObject new];
  MTLBinaryArchiveDescriptor *metallib = [MTLBinaryArchiveDescriptor new];
  metallib.url = [NSURL fileURLWithPath:
      @"/System/Library/PrivateFrameworks/CameraUI.framework/ShutterLiquid.metallib"];
  NSError *errorA = nil;
  NSError *errorB = nil;
  id archiveA = [deviceA newBinaryArchiveWithDescriptor:metallib error:&errorA];
  id archiveB = [deviceB newBinaryArchiveWithDescriptor:metallib error:&errorB];
  assert(archiveA == emptyArchiveTokenA && archiveA != emptyArchiveTokenB);
  assert(archiveB == emptyArchiveTokenB && archiveB != emptyArchiveTokenA);
  assert(errorA == nil && errorB == nil);
  assert(deviceA.archiveCalls == 2 && deviceB.archiveCalls == 2);

  FakeMetalDeviceChild *child = [FakeMetalDeviceChild new];
  assert(installArchiveHookOnDevice(child) == YES);
  ArchiveHookRecord *recordChild = findArchiveHookRecordLocked([FakeMetalDeviceChild class]);
  assert(recordChild != NULL && recordChild->state == ArchiveHookInstalled);
  assert(recordChild->originalIMP == originalA);
  assert(class_getMethodImplementation([FakeMetalDeviceA class], selector) ==
         (IMP)newArchiveFallback);
  NSError *childError = nil;
  id childArchive = [child newBinaryArchiveWithDescriptor:metallib error:&childError];
  assert(childArchive == emptyArchiveTokenA && childError == nil);
  assert(deviceA.archiveCalls == 2);
  assert(child.archiveCalls == 2);
  printf("Test E PASS: classes=2 independent_original_imps=YES parent_intact=YES records=%zu installs=%u\n",
         archiveHookRecordCount, archiveHookInstallCount);
}

static void testG(void) {
  size_t recordsBefore = archiveHookRecordCount;
  assert(installArchiveHookOnDevice(nil) == NO);
  assert(archiveHookRecordCount == recordsBefore);

  FakeMetalDeviceA *deviceA = [FakeMetalDeviceA new];
  NSError *error = nil;
  MTLBinaryArchiveDescriptor *other = [MTLBinaryArchiveDescriptor new];
  other.url = [NSURL fileURLWithPath:@"/tmp/not-an-archive.txt"];
  assert([deviceA newBinaryArchiveWithDescriptor:other error:&error] == nil);
  assert(error != nil);
  assert(deviceA.archiveCalls == 1);

  error = nil;
  MTLBinaryArchiveDescriptor *remote = [MTLBinaryArchiveDescriptor new];
  remote.url = [NSURL URLWithString:@"https://example.invalid/ShutterLiquid.metallib"];
  assert([deviceA newBinaryArchiveWithDescriptor:remote error:&error] == nil);
  assert(error != nil);
  assert(deviceA.archiveCalls == 2);

  MTLBinaryArchiveDescriptor *upper = [MTLBinaryArchiveDescriptor new];
  upper.url = [NSURL fileURLWithPath:@"/tmp/ShutterLiquid.METALLIB"];
  error = [NSError errorWithDomain:@"stale" code:77 userInfo:nil];
  id uppercaseArchive = [deviceA newBinaryArchiveWithDescriptor:upper error:&error];
  assert(uppercaseArchive == emptyArchiveTokenA);
  assert(error == nil);
  assert(deviceA.archiveCalls == 4);

  error = nil;
  MTLBinaryArchiveDescriptor *empty = [MTLBinaryArchiveDescriptor new];
  assert([deviceA newBinaryArchiveWithDescriptor:empty error:&error] == emptyArchiveTokenA);
  assert(deviceA.archiveCalls == 5);

  error = nil;
  assert([deviceA newBinaryArchiveWithDescriptor:nil error:&error] == emptyArchiveTokenA);
  assert(deviceA.archiveCalls == 6);

  FakeMetalDeviceOriginalSuccess *success = [FakeMetalDeviceOriginalSuccess new];
  assert(installArchiveHookOnDevice(success) == YES);
  error = nil;
  MTLBinaryArchiveDescriptor *metallib = [MTLBinaryArchiveDescriptor new];
  metallib.url = [NSURL fileURLWithPath:
      @"/System/Library/PrivateFrameworks/CameraUI.framework/ShutterLiquid.metallib"];
  id unchanged = [success newBinaryArchiveWithDescriptor:metallib error:&error];
  assert(unchanged == emptyArchiveTokenB);
  assert(success.archiveCalls == 1);
  assert(error != nil && error.code == 9);
  printf("Test G PASS: metallib_fallback=YES non_metallib_unchanged=YES original_non_nil_preserved=YES nil_device_safe=YES\n");
}

int main(void) {
  @autoreleasepool {
    assert(separateWideStream(@[@{@"uniqueName": @"Back Camera", @"iDroidStream": @5}]) == YES);
    testA();
    testB();
    testE();
    testG();
  }
  return 0;
}
