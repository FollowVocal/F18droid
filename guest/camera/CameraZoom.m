// SPDX-License-Identifier: GPL-3.0-or-later
#import <Foundation/Foundation.h>
#import <objc/runtime.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>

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

static void cameraZoomLog(const char *format, ...) __attribute__((format(printf, 1, 2)));
static void cameraZoomLog(const char *format, ...) {
  char message[512];
  va_list args;
  va_start(args, format);
  vsnprintf(message, sizeof message, format, args);
  va_end(args);
  fprintf(stderr, "idroid-camera-zoom: %s\n", message);
  fflush(stderr);
}

// CameraUI on 22G100 (-[CAMLiquidShutterRenderer initWithDevice:commandQueue:pixelFormat:])
// loads ShutterLiquid.metallib as an MTLBinaryArchive. That file is a Mach-O-wrapped metallib,
// which the guest Metal bundle's binary archive reader does not recognize and answers nil for.
// CameraUI does not handle that nil: it puts the archive into +[NSArray arrayWithObjects:count:],
// which throws NSInvalidArgumentException. For a descriptor with no URL the same device returns
// an empty archive, and CameraUI's own pipeline fallback then drops binaryArchives and compiles
// from the default library. Translate a rejected .metallib URL into that empty archive; other
// archive requests keep the device's answer unchanged.

typedef enum {
  ArchiveHookNotInstalled = 0,
  ArchiveHookInstalling = 1,
  ArchiveHookInstalled = 2,
  ArchiveHookFailed = 3,
} ArchiveHookState;

#define MAX_ARCHIVE_HOOK_CLASSES 32

typedef struct {
  Class targetClass;
  IMP originalIMP;
  ArchiveHookState state;
  char lastError[256];
} ArchiveHookRecord;

static ArchiveHookRecord archiveHookRecords[MAX_ARCHIVE_HOOK_CLASSES];
static size_t archiveHookRecordCount = 0;
static pthread_mutex_t archiveHookLock = PTHREAD_MUTEX_INITIALIZER;
static unsigned archiveHookInstallCount = 0;
static char archiveHookLastError[256] = "";

static ArchiveHookRecord *findArchiveHookRecordLocked(Class targetClass) {
  for (size_t i = 0; i < archiveHookRecordCount; ++i) {
    if (archiveHookRecords[i].targetClass == targetClass) return &archiveHookRecords[i];
  }
  return NULL;
}

static void recordArchiveHookFailureLocked(Class targetClass, ArchiveHookRecord *record,
                                           const char *format, ...)
    __attribute__((format(printf, 3, 4)));
static void recordArchiveHookFailureLocked(Class targetClass, ArchiveHookRecord *record,
                                           const char *format, ...) {
  char reason[256];
  va_list args;
  va_start(args, format);
  vsnprintf(reason, sizeof reason, format, args);
  va_end(args);
  snprintf(archiveHookLastError, sizeof archiveHookLastError, "%s", reason);
  if (record != NULL) {
    record->state = ArchiveHookFailed;
    snprintf(record->lastError, sizeof record->lastError, "%s", reason);
  }
  cameraZoomLog("archive hook NOT installed on %s: %s", class_getName(targetClass), reason);
}

static Method findDirectInstanceMethod(Class cls, SEL selector) {
  unsigned int count = 0;
  Method *methods = class_copyMethodList(cls, &count);
  Method found = NULL;
  for (unsigned int i = 0; i < count; ++i) {
    if (sel_isEqual(method_getName(methods[i]), selector)) {
      found = methods[i];
      break;
    }
  }
  free(methods);
  return found;
}

static BOOL validateArchiveHookMethod(Method method, const char *class_name,
                                      char *reason, size_t reason_size) {
  if (method == NULL) {
    snprintf(reason, reason_size, "method not found");
    return NO;
  }
  if (method_getImplementation(method) == NULL) {
    snprintf(reason, reason_size, "method has NULL IMP");
    return NO;
  }
  const char *encoding = method_getTypeEncoding(method);
  if (encoding == NULL) {
    snprintf(reason, reason_size, "method has NULL type encoding");
    return NO;
  }
  unsigned int arguments = method_getNumberOfArguments(method);
  if (arguments != 4) {
    snprintf(reason, reason_size, "unexpected argument count %u (expected 4); encoding=%s",
             arguments, encoding);
    return NO;
  }
  char return_type[64] = {0};
  method_getReturnType(method, return_type, sizeof return_type);
  if (return_type[0] != '@' || return_type[1] != '\0') {
    snprintf(reason, reason_size, "unexpected return type \"%s\"; encoding=%s",
             return_type, encoding);
    return NO;
  }
  char argument_type[64] = {0};
  method_getArgumentType(method, 0, argument_type, sizeof argument_type);
  if (argument_type[0] != '@') {
    snprintf(reason, reason_size, "unexpected self type \"%s\"; encoding=%s",
             argument_type, encoding);
    return NO;
  }
  method_getArgumentType(method, 1, argument_type, sizeof argument_type);
  if (argument_type[0] != ':') {
    snprintf(reason, reason_size, "unexpected selector type \"%s\"; encoding=%s",
             argument_type, encoding);
    return NO;
  }
  method_getArgumentType(method, 2, argument_type, sizeof argument_type);
  if (argument_type[0] != '@') {
    snprintf(reason, reason_size, "descriptor argument is not an object (\"%s\"); encoding=%s",
             argument_type, encoding);
    return NO;
  }
  method_getArgumentType(method, 3, argument_type, sizeof argument_type);
  if (argument_type[0] != '^') {
    snprintf(reason, reason_size, "error argument is not a pointer (\"%s\"); encoding=%s",
             argument_type, encoding);
    return NO;
  }
  (void)class_name;
  return YES;
}

static IMP originalArchiveIMPForSelf(id self) {
  Class cls = object_getClass(self);
  IMP original = NULL;
  pthread_mutex_lock(&archiveHookLock);
  for (Class current = cls; current != Nil; current = class_getSuperclass(current)) {
    ArchiveHookRecord *record = findArchiveHookRecordLocked(current);
    if (record != NULL && record->originalIMP != NULL) {
      original = record->originalIMP;
      break;
    }
  }
  pthread_mutex_unlock(&archiveHookLock);
  return original;
}

static id newArchiveFallback(id self, SEL cmd, id descriptor, NSError **error) {
  IMP original = originalArchiveIMPForSelf(self);
  if (original == NULL) {
    cameraZoomLog("archive fallback has no saved original IMP for %s; returning nil",
                  class_getName(object_getClass(self)));
    return nil;
  }
  id archive = ((id (*)(id, SEL, id, NSError **))original)(self, cmd, descriptor, error);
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
  id fallback = ((id (*)(id, SEL, id, NSError **))original)(self, cmd, emptyDescriptor, error);
  if (fallback != nil) {
    if (error != NULL) *error = nil;
    cameraZoomLog("%s rejected by Metal; using empty archive",
                  url.lastPathComponent.UTF8String ?: "metallib");
  }
  return fallback;
}

static BOOL installArchiveHookOnDevice(id device) {
  if (device == nil) return NO;
  Class deviceClass = object_getClass(device);
  if (deviceClass == Nil) return NO;
  SEL selector = NSSelectorFromString(@"newBinaryArchiveWithDescriptor:error:");

  pthread_mutex_lock(&archiveHookLock);
  ArchiveHookRecord *record = findArchiveHookRecordLocked(deviceClass);
  if (record != NULL) {
    BOOL installed = record->state == ArchiveHookInstalled;
    pthread_mutex_unlock(&archiveHookLock);
    return installed;
  }
  if (archiveHookRecordCount >= MAX_ARCHIVE_HOOK_CLASSES) {
    recordArchiveHookFailureLocked(deviceClass, NULL, "archive hook class table is full (%d)",
                                   MAX_ARCHIVE_HOOK_CLASSES);
    pthread_mutex_unlock(&archiveHookLock);
    return NO;
  }
  record = &archiveHookRecords[archiveHookRecordCount++];
  memset(record, 0, sizeof *record);
  record->targetClass = deviceClass;
  record->state = ArchiveHookInstalling;

  Method resolved = class_getInstanceMethod(deviceClass, selector);
  char reason[256] = {0};
  if (!validateArchiveHookMethod(resolved, class_getName(deviceClass), reason, sizeof reason)) {
    recordArchiveHookFailureLocked(deviceClass, record, "%s", reason);
    pthread_mutex_unlock(&archiveHookLock);
    return NO;
  }
  IMP original = method_getImplementation(resolved);
  if (original == (IMP)newArchiveFallback) {
    // The class already executes this exact hook, normally by inheriting a hooked superclass.
    // Reuse the ancestor's saved original so a subclass override never calls itself recursively.
    for (Class current = class_getSuperclass(deviceClass);
         current != Nil; current = class_getSuperclass(current)) {
      ArchiveHookRecord *ancestor = findArchiveHookRecordLocked(current);
      if (ancestor != NULL && ancestor->originalIMP != NULL) {
        original = ancestor->originalIMP;
        break;
      }
    }
    if (original == (IMP)newArchiveFallback || original == NULL) {
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "method already points to archive fallback without saved IMP");
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
  }

  // Publish the original IMP before exposing the replacement so a concurrent message to
  // an already-hooked instance can never observe the shim without its saved original.
  record->originalIMP = original;
  Method direct = findDirectInstanceMethod(deviceClass, selector);
  if (direct != NULL) {
    IMP current = method_getImplementation(direct);
    if (current == (IMP)newArchiveFallback) {
      record->originalIMP = NULL;
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "method already points to archive fallback without record");
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
    IMP replaced = method_setImplementation(direct, (IMP)newArchiveFallback);
    if (replaced == NULL || replaced != original) {
      if (replaced != NULL) method_setImplementation(direct, replaced);
      record->originalIMP = NULL;
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "concurrent IMP change (expected=%p actual=%p)",
                                     (void *)original, (void *)replaced);
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
  } else {
    const char *encoding = method_getTypeEncoding(resolved);
    if (!class_addMethod(deviceClass, selector, (IMP)newArchiveFallback, encoding)) {
      record->originalIMP = NULL;
      recordArchiveHookFailureLocked(deviceClass, record,
                                     "could not add class-local override; encoding=%s",
                                     encoding);
      pthread_mutex_unlock(&archiveHookLock);
      return NO;
    }
  }

  record->state = ArchiveHookInstalled;
  archiveHookInstallCount++;
  cameraZoomLog("archive hook installed: class=%s original=%p encoding=%s",
                class_getName(deviceClass), (void *)original,
                method_getTypeEncoding(resolved) ?: "<null>");
  pthread_mutex_unlock(&archiveHookLock);
  return YES;
}

// The Metal device exists only after CameraUI has created it. Hook CameraUI's shutter renderer
// initializer (loaded with Camera.app) to install the device hook just before the archive load.
typedef enum {
  ShutterHookNotInstalled = 0,
  ShutterHookInstalling = 1,
  ShutterHookInstalled = 2,
  ShutterHookFailed = 3,
} ShutterHookState;

static ShutterHookState shutterHookState = ShutterHookNotInstalled;
static char shutterHookLastError[256] = "";
static IMP originalShutterInit = NULL;
static pthread_mutex_t shutterHookLock = PTHREAD_MUTEX_INITIALIZER;
static unsigned shutterHookInstallCount = 0;
static BOOL shutterHookPendingLogged = NO;

static const char *kExpectedShutterInitEncoding = "@40@0:8@16@24Q32";

static const char *shutterHookStateName(ShutterHookState state) __attribute__((unused));
static const char *shutterHookStateName(ShutterHookState state) {
  switch (state) {
    case ShutterHookNotInstalled: return "NOT_INSTALLED";
    case ShutterHookInstalling: return "INSTALLING";
    case ShutterHookInstalled: return "INSTALLED";
    case ShutterHookFailed: return "FAILED";
  }
  return "UNKNOWN";
}

static id shutterInitShim(id self, SEL cmd, id device, id commandQueue, NSUInteger pixelFormat) {
  if (!installArchiveHookOnDevice(device) && device != nil) {
    cameraZoomLog("archive hook unavailable for %s; continuing with original Metal behavior",
                  class_getName(object_getClass(device)));
  }
  IMP original = __atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE);
  if (original == NULL) {
    cameraZoomLog("shutter initializer reached without saved original IMP; returning nil");
    return nil;
  }
  return ((id (*)(id, SEL, id, id, NSUInteger))original)(
      self, cmd, device, commandQueue, pixelFormat);
}

static BOOL validateShutterInitMethod(Class targetClass, Method method,
                                      char *reason, size_t reason_size) {
  if (method == NULL) {
    snprintf(reason, reason_size, "method not found on %s", class_getName(targetClass));
    return NO;
  }
  if (method_getImplementation(method) == NULL) {
    snprintf(reason, reason_size, "method has NULL IMP; class=%s encoding=%s",
             class_getName(targetClass), method_getTypeEncoding(method) ?: "<null>");
    return NO;
  }
  const char *encoding = method_getTypeEncoding(method);
  if (encoding == NULL) {
    snprintf(reason, reason_size, "method has NULL type encoding; class=%s",
             class_getName(targetClass));
    return NO;
  }
  unsigned int arguments = method_getNumberOfArguments(method);
  if (arguments != 5) {
    snprintf(reason, reason_size,
             "unexpected argument count %u (expected 5 including self/_cmd); actual encoding=%s",
             arguments, encoding);
    return NO;
  }
  char return_type[64] = {0};
  method_getReturnType(method, return_type, sizeof return_type);
  if (return_type[0] != '@' || return_type[1] != '\0') {
    snprintf(reason, reason_size, "unexpected return type \"%s\"; actual encoding=%s",
             return_type, encoding);
    return NO;
  }
  const char expected_argument_types[5] = {'@', ':', '@', '@', 'Q'};
  for (unsigned int i = 0; i < 5; ++i) {
    char argument_type[64] = {0};
    method_getArgumentType(method, i, argument_type, sizeof argument_type);
    if (argument_type[0] != expected_argument_types[i]) {
      snprintf(reason, reason_size,
               "argument %u type \"%s\" does not match expected '%c'; actual encoding=%s",
               i, argument_type, expected_argument_types[i], encoding);
      return NO;
    }
  }
  if (sizeof(NSUInteger) != 8) {
    snprintf(reason, reason_size, "NSUInteger is not 64-bit; ABI cannot match %s",
             kExpectedShutterInitEncoding);
    return NO;
  }
  if (strcmp(encoding, kExpectedShutterInitEncoding) != 0) {
    snprintf(reason, reason_size, "ABI type encoding mismatch: expected=%s actual=%s",
             kExpectedShutterInitEncoding, encoding);
    return NO;
  }
  return YES;
}

static BOOL installShutterHook(void) {
  pthread_mutex_lock(&shutterHookLock);
  if (shutterHookState == ShutterHookInstalled) {
    pthread_mutex_unlock(&shutterHookLock);
    return YES;
  }
  if (shutterHookState == ShutterHookFailed) {
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }
  if (shutterHookState == ShutterHookInstalling) {
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  Class cameraUI = NSClassFromString(@"CAMLiquidShutterRenderer");
  if (cameraUI == Nil) {
    shutterHookState = ShutterHookNotInstalled;
    if (!shutterHookPendingLogged) {
      cameraZoomLog("shutter hook pending: CameraUI class CAMLiquidShutterRenderer is not registered yet");
      shutterHookPendingLogged = YES;
    }
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  shutterHookState = ShutterHookInstalling;
  SEL selector = NSSelectorFromString(@"initWithDevice:commandQueue:pixelFormat:");
  Method resolved = class_getInstanceMethod(cameraUI, selector);
  Method direct = findDirectInstanceMethod(cameraUI, selector);
  if (direct == NULL) {
    if (resolved == NULL) {
      snprintf(shutterHookLastError, sizeof shutterHookLastError,
               "selector initWithDevice:commandQueue:pixelFormat: not found on CAMLiquidShutterRenderer");
    } else {
      snprintf(shutterHookLastError, sizeof shutterHookLastError,
               "method is inherited from %s; refusing to modify superclass",
               class_getName(class_getSuperclass(cameraUI)));
    }
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  IMP current = method_getImplementation(direct);
  if (current == (IMP)shutterInitShim) {
    IMP saved = __atomic_load_n(&originalShutterInit, __ATOMIC_ACQUIRE);
    if (saved != NULL) {
      shutterHookState = ShutterHookInstalled;
      pthread_mutex_unlock(&shutterHookLock);
      return YES;
    }
    snprintf(shutterHookLastError, sizeof shutterHookLastError,
             "method already points to shutter shim without a saved original IMP");
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  char reason[256] = {0};
  if (!validateShutterInitMethod(cameraUI, direct, reason, sizeof reason)) {
    snprintf(shutterHookLastError, sizeof shutterHookLastError, "%s", reason);
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  // Publish the original IMP before exposing the shim so any concurrent initializer call
  // enters a valid trampoline instead of observing a NULL function pointer.
  __atomic_store_n(&originalShutterInit, current, __ATOMIC_RELEASE);
  IMP replaced = method_setImplementation(direct, (IMP)shutterInitShim);
  if (replaced == NULL || replaced != current) {
    if (replaced != NULL) method_setImplementation(direct, replaced);
    __atomic_store_n(&originalShutterInit, NULL, __ATOMIC_RELEASE);
    snprintf(shutterHookLastError, sizeof shutterHookLastError,
             "concurrent IMP change while installing (expected=%p actual=%p)",
             (void *)current, (void *)replaced);
    shutterHookState = ShutterHookFailed;
    cameraZoomLog("shutter hook NOT installed: %s", shutterHookLastError);
    pthread_mutex_unlock(&shutterHookLock);
    return NO;
  }

  shutterHookState = ShutterHookInstalled;
  shutterHookInstallCount++;
  shutterHookPendingLogged = NO;
  cameraZoomLog("shutter hook installed: class=CAMLiquidShutterRenderer original=%p encoding=%s",
                (void *)current, method_getTypeEncoding(direct) ?: "<null>");
  pthread_mutex_unlock(&shutterHookLock);
  return YES;
}

// CameraUI is normally linked into Camera.app, and the constructor above sees its
// Objective-C classes already realized. If CameraUI is instead loaded later with dlopen,
// interpose dlopen (dyld __DATA,__interpose) and install the hook after the real dlopen
// returns and before the caller can invoke CAMLiquidShutterRenderer's initializer.
// This is not polling or a fixed sleep: it is one class lookup per outermost dlopen call,
// and becomes a no-op after the hook reaches INSTALLED or FAILED.
static void *(*realCameraZoomDlopen)(const char *, int);
static __thread int cameraZoomDlopenDepth;

static void *cameraZoomDlopen(const char *path, int mode) {
  if (realCameraZoomDlopen == NULL) realCameraZoomDlopen = (void *)dlopen;
  if (realCameraZoomDlopen == (void *)&cameraZoomDlopen) {
    cameraZoomLog("dlopen interposer resolved itself as real dlopen; refusing recursion");
    return NULL;
  }
  cameraZoomDlopenDepth++;
  void *handle = realCameraZoomDlopen(path, mode);
  cameraZoomDlopenDepth--;
  if (cameraZoomDlopenDepth == 0 && handle != NULL) installShutterHook();
  return handle;
}

__attribute__((used)) static struct {
  const void *replacement;
  const void *replacee;
} cameraZoomDlopenInterpose __attribute__((section("__DATA,__interpose"))) = {
  (const void *)&cameraZoomDlopen,
  (const void *)&dlopen,
};

__attribute__((constructor)) static void installCameraZoom(void) {
  @autoreleasepool {
    installShutterHook();
    Class capabilities = NSClassFromString(@"CAMCaptureCapabilities");
    Method method = capabilities == Nil
        ? NULL
        : class_getInstanceMethod(capabilities,
            NSSelectorFromString(@"superWideToWideZoomFactorForDevicePosition:"));
    if (!method || strcmp(method_getTypeEncoding(method), "d24@0:8q16")) return;
    NSDictionary *profile = [NSDictionary dictionaryWithContentsOfFile:
        @"/System/Library/PrivateFrameworks/CMCapture.framework/D27/AVCaptureSession.plist"];
    if (!separateWideStream(profile[@"AVCaptureDevices"])) return;
    originalFactor = (void *)method_setImplementation(method, (IMP)wideFactor);
  }
}
