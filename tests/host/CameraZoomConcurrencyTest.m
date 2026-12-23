// SPDX-License-Identifier: GPL-3.0-or-later
// Test F: concurrent shutter-hook installation and archive-hook installation must be
// serialized, preserve one original IMP and publish one consistent state.
#import "../../guest/camera/CameraZoom.m"
#import <Metal/Metal.h>
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>

#define THREAD_COUNT 16

typedef struct {
  pthread_mutex_t mutex;
  pthread_cond_t condition;
  int waiting;
  int generation;
  int total;
} TestBarrier;

static TestBarrier startBarrier;

static void barrier_init(TestBarrier *barrier, int total) {
  pthread_mutex_init(&barrier->mutex, NULL);
  pthread_cond_init(&barrier->condition, NULL);
  barrier->waiting = 0;
  barrier->generation = 0;
  barrier->total = total;
}

static void barrier_wait(TestBarrier *barrier) {
  pthread_mutex_lock(&barrier->mutex);
  int generation = barrier->generation;
  if (++barrier->waiting == barrier->total) {
    barrier->waiting = 0;
    barrier->generation++;
    pthread_cond_broadcast(&barrier->condition);
  } else {
    while (generation == barrier->generation)
      pthread_cond_wait(&barrier->condition, &barrier->mutex);
  }
  pthread_mutex_unlock(&barrier->mutex);
}

static void barrier_destroy(TestBarrier *barrier) {
  pthread_cond_destroy(&barrier->condition);
  pthread_mutex_destroy(&barrier->mutex);
}
static atomic_int shutterSuccesses;
static atomic_int archiveSuccesses;
static id emptyArchiveToken;
static int shutterOriginalCalls;
static int archiveOriginalCalls;

@interface CAMLiquidShutterRenderer : NSObject
@end
@implementation CAMLiquidShutterRenderer
- (instancetype)initWithDevice:(id)device
                  commandQueue:(id)commandQueue
                   pixelFormat:(NSUInteger)pixelFormat {
  (void)device;
  (void)commandQueue;
  (void)pixelFormat;
  shutterOriginalCalls++;
  return [super init];
}
@end

@interface FakeConcurrentMetalDevice : NSObject
@end
@implementation FakeConcurrentMetalDevice
- (id)newBinaryArchiveWithDescriptor:(MTLBinaryArchiveDescriptor *)descriptor
                               error:(NSError **)error {
  archiveOriginalCalls++;
  NSURL *url = [descriptor respondsToSelector:@selector(url)]
      ? [descriptor valueForKey:@"url"] : nil;
  if (url != nil) {
    if (error) *error = [NSError errorWithDomain:@"fake.metal.concurrent" code:1 userInfo:nil];
    return nil;
  }
  return emptyArchiveToken;
}
@end

static void *installShutterThread(void *arg) {
  (void)arg;
  barrier_wait(&startBarrier);
  if (installShutterHook()) atomic_fetch_add(&shutterSuccesses, 1);
  return NULL;
}

static void *installArchiveThread(void *arg) {
  id device = (__bridge id)arg;
  barrier_wait(&startBarrier);
  if (installArchiveHookOnDevice(device)) atomic_fetch_add(&archiveSuccesses, 1);
  return NULL;
}

int main(void) {
  @autoreleasepool {
    Class cls = NSClassFromString(@"CAMLiquidShutterRenderer");
    SEL sel = NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:");
    Method method = findDirectInstanceMethod(cls, sel);
    assert(method != NULL);
    IMP savedOriginal = __atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE);
    assert(shutterHookState == ShutterHookInstalled && savedOriginal != NULL);

    // Restore the pre-hook method so all threads race on a real first installation.
    pthread_mutex_lock(&shutterHookLock);
    method_setImplementation(method, savedOriginal);
    __atomic_store_n(&originalShutterInit, NULL, __ATOMIC_RELEASE);
    shutterHookState = ShutterHookNotInstalled;
    shutterHookInstallCount = 0;
    shutterHookLastError[0] = '\0';
    shutterHookPendingLogged = NO;
    pthread_mutex_unlock(&shutterHookLock);

    atomic_store(&shutterSuccesses, 0);
    barrier_init(&startBarrier, THREAD_COUNT);
    pthread_t threads[THREAD_COUNT];
    for (int i = 0; i < THREAD_COUNT; ++i)
      assert(pthread_create(&threads[i], NULL, installShutterThread, NULL) == 0);
    for (int i = 0; i < THREAD_COUNT; ++i) assert(pthread_join(threads[i], NULL) == 0);
    barrier_destroy(&startBarrier);

    assert(atomic_load(&shutterSuccesses) == THREAD_COUNT);
    assert(shutterHookState == ShutterHookInstalled);
    assert(shutterHookInstallCount == 1);
    assert(__atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE) == savedOriginal);
    assert(method_getImplementation(method) == (IMP)shutterInitShim);
    CAMLiquidShutterRenderer *renderer = [[CAMLiquidShutterRenderer alloc]
        initWithDevice:nil commandQueue:nil pixelFormat:0x50];
    assert(renderer != nil && shutterOriginalCalls == 1);

    emptyArchiveToken = [NSObject new];
    FakeConcurrentMetalDevice *device = [FakeConcurrentMetalDevice new];
    Class deviceClass = [FakeConcurrentMetalDevice class];
    IMP archiveOriginal = class_getMethodImplementation(deviceClass,
        NSSelectorFromString(@"newBinaryArchiveWithDescriptor:error:"));
    size_t recordsBefore = archiveHookRecordCount;
    unsigned installsBefore = archiveHookInstallCount;
    atomic_store(&archiveSuccesses, 0);
    barrier_init(&startBarrier, THREAD_COUNT);
    for (int i = 0; i < THREAD_COUNT; ++i)
      assert(pthread_create(&threads[i], NULL, installArchiveThread, (__bridge void *)device) == 0);
    for (int i = 0; i < THREAD_COUNT; ++i) assert(pthread_join(threads[i], NULL) == 0);
    barrier_destroy(&startBarrier);
    assert(atomic_load(&archiveSuccesses) == THREAD_COUNT);
    assert(archiveHookRecordCount == recordsBefore + 1);
    assert(archiveHookInstallCount == installsBefore + 1);
    ArchiveHookRecord *record = findArchiveHookRecordLocked(deviceClass);
    assert(record != NULL && record->state == ArchiveHookInstalled);
    assert(record->originalIMP == archiveOriginal);
    MTLBinaryArchiveDescriptor *metallib = [MTLBinaryArchiveDescriptor new];
    metallib.url = [NSURL fileURLWithPath:@"/tmp/ShutterLiquid.metallib"];
    NSError *error = nil;
    id archive = [device newBinaryArchiveWithDescriptor:metallib error:&error];
    assert(archive == emptyArchiveToken && error == nil);
    assert(archiveOriginalCalls == 2);

    printf("Test F PASS: threads=%d shutter_installs=1 archive_installs=1 "
           "original_imps_preserved=YES race_free=YES\n", THREAD_COUNT);
  }
  return 0;
}
