// SPDX-License-Identifier: GPL-3.0-or-later
// Low-intrusion ImageIO public.heic destination bridge.
// Injected via DYLD_INSERT_LIBRARIES only into iOS 18 phone GUI apps (excluding Camera/SpringBoard).
// For CGImageDestination of type public.heic, intercepts Finalize and routes the retained CGImage
// through the existing mode 11 Android HEIF bridge; on bridge failure falls back to native Finalize.
// Non-HEIC types are untouched. Does not patch private CMPhoto slots or modify binaries on disk.
#import <CoreFoundation/CoreFoundation.h>
#import <CoreGraphics/CoreGraphics.h>
#import <ImageIO/ImageIO.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>

extern CFDataRef IDroidHeifEncodeCGImage(CGImageRef image, double quality, int degrees,
                                         char *errBuf, size_t errLen) CF_RETURNS_RETAINED;

typedef CGImageDestinationRef (*CreateDataFn)(CFAllocatorRef, CFMutableDataRef, CFStringRef, size_t, CFDictionaryRef);
typedef CGImageDestinationRef (*CreateURLFn)(CFAllocatorRef, CFURLRef, CFStringRef, size_t, CFDictionaryRef);
typedef void (*AddImageFn)(CGImageDestinationRef, CGImageRef, CFDictionaryRef);
typedef bool (*FinalizeFn)(CGImageDestinationRef);

static CreateDataFn realCreateData;
static CreateURLFn realCreateURL;
static AddImageFn realAddImage;
static FinalizeFn realFinalize;

#define SHIM_MAX_TRACKED 64
typedef struct {
  void *dest;
  CFMutableDataRef data; // retained
  CGImageRef image;      // retained
  bool isHeic;
} ShimEntry;
static ShimEntry g_entries[SHIM_MAX_TRACKED];
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

static bool is_heic_type(CFStringRef type) {
  return type && CFStringCompare(type, CFSTR("public.heic"), 0) == kCFCompareEqualTo;
}

static ShimEntry *find_slot_locked(void *dest, bool create) {
  for (int i = 0; i < SHIM_MAX_TRACKED; ++i)
    if (g_entries[i].dest == dest) return &g_entries[i];
  if (!create) return NULL;
  for (int i = 0; i < SHIM_MAX_TRACKED; ++i)
    if (!g_entries[i].dest) return &g_entries[i];
  // Table full: evict slot 0 cleanly rather than leaking without bound.
  if (g_entries[0].data) { CFRelease(g_entries[0].data); g_entries[0].data = NULL; }
  if (g_entries[0].image) { CGImageRelease(g_entries[0].image); g_entries[0].image = NULL; }
  return &g_entries[0];
}

static void clear_entry(ShimEntry *e) {
  if (e->data) { CFRelease(e->data); e->data = NULL; }
  if (e->image) { CGImageRelease(e->image); e->image = NULL; }
  e->dest = NULL;
  e->isHeic = false;
}

static CGImageDestinationRef shimCreateData(CFAllocatorRef alloc, CFMutableDataRef data,
                                            CFStringRef type, size_t count, CFDictionaryRef opts) {
  CGImageDestinationRef dest = realCreateData ? realCreateData(alloc, data, type, count, opts) : NULL;
  if (dest && is_heic_type(type) && data) {
    pthread_mutex_lock(&g_lock);
    ShimEntry *e = find_slot_locked(dest, true);
    clear_entry(e);
    e->dest = dest;
    e->isHeic = true;
    e->data = (CFMutableDataRef)CFRetain(data);
    pthread_mutex_unlock(&g_lock);
  }
  return dest;
}

static CGImageDestinationRef shimCreateURL(CFAllocatorRef alloc, CFURLRef url,
                                           CFStringRef type, size_t count, CFDictionaryRef opts) {
  // URL-backed destinations are left to native behavior (CreateWithData is the common app path);
  // do not track them so Finalize passes straight through.
  return realCreateURL ? realCreateURL(alloc, url, type, count, opts) : NULL;
}

static void shimAddImage(CGImageDestinationRef dest, CGImageRef image, CFDictionaryRef props) {
  if (realAddImage) realAddImage(dest, image, props);
  if (!dest || !image) return;
  pthread_mutex_lock(&g_lock);
  ShimEntry *e = find_slot_locked(dest, false);
  if (!e || e->dest != dest || !e->isHeic) {
    pthread_mutex_unlock(&g_lock);
    return;
  }
  if (e->image) CGImageRelease(e->image);
  e->image = (CGImageRef)CGImageRetain(image);
  pthread_mutex_unlock(&g_lock);
}

static bool shimFinalize(CGImageDestinationRef dest) {
  if (!dest) return realFinalize ? realFinalize(dest) : false;
  pthread_mutex_lock(&g_lock);
  ShimEntry *e = find_slot_locked(dest, false);
  CFMutableDataRef data = NULL;
  CGImageRef image = NULL;
  if (e && e->dest == dest && e->data && e->image) {
    data = (CFMutableDataRef)CFRetain(e->data);
    image = (CGImageRef)CGImageRetain(e->image);
    clear_entry(e);
  } else if (e) {
    clear_entry(e);
  }
  pthread_mutex_unlock(&g_lock);

  if (data && image) {
    char err[256];
    err[0] = 0;
    CFDataRef out = IDroidHeifEncodeCGImage(image, 0.92, 0, err, sizeof(err));
    if (out && CFDataGetLength(out) >= 16) {
      const UInt8 *p = CFDataGetBytePtr(out);
      if (memcmp(p + 4, "ftyp", 4) == 0) {
        CFDataReplaceBytes(data, CFRangeMake(0, CFDataGetLength(data)), p, CFDataGetLength(out));
        fprintf(stderr, "[idroid-heif-shim] public.heic CGImageDestinationFinalize bridged bytes=%ld\n",
                (long)CFDataGetLength(out));
        CFRelease(out);
        CFRelease(data);
        CGImageRelease(image);
        return true;
      }
      CFRelease(out);
    }
    fprintf(stderr, "[idroid-heif-shim] bridge failed (%s), falling back to native Finalize\n", err);
  }
  if (data) CFRelease(data);
  if (image) CGImageRelease(image);
  return realFinalize ? realFinalize(dest) : false;
}

__attribute__((used, section("__DATA,__interpose"))) static const struct {
  const void *replacement;
  const void *replacee;
} heifInterpose[] = {
  { (const void *)&shimCreateData, (const void *)&CGImageDestinationCreateWithData },
  { (const void *)&shimCreateURL, (const void *)&CGImageDestinationCreateWithURL },
  { (const void *)&shimAddImage, (const void *)&CGImageDestinationAddImage },
  { (const void *)&shimFinalize, (const void *)&CGImageDestinationFinalize },
};

__attribute__((constructor)) static void initHeifShim(void) {
  // Resolve real entry points after ImageIO from the shared cache, bypassing this interposer.
  void *h = dlopen("/System/Library/Frameworks/ImageIO.framework/ImageIO", RTLD_LAZY);
  if (!h) h = RTLD_DEFAULT;
  // Search from the ImageIO image handle directly to avoid resolving our own interposed bindings.
  if (h && h != RTLD_DEFAULT) {
    realCreateData = (CreateDataFn)dlsym(h, "CGImageDestinationCreateWithData");
    realCreateURL = (CreateURLFn)dlsym(h, "CGImageDestinationCreateWithURL");
    realAddImage = (AddImageFn)dlsym(h, "CGImageDestinationAddImage");
    realFinalize = (FinalizeFn)dlsym(h, "CGImageDestinationFinalize");
  }
  if ((void *)realCreateData == (void *)&shimCreateData) realCreateData = NULL;
  if ((void *)realCreateURL == (void *)&shimCreateURL) realCreateURL = NULL;
  if ((void *)realAddImage == (void *)&shimAddImage) realAddImage = NULL;
  if ((void *)realFinalize == (void *)&shimFinalize) realFinalize = NULL;
  if (!realCreateData) realCreateData = (CreateDataFn)dlsym(RTLD_NEXT, "CGImageDestinationCreateWithData");
  if (!realCreateURL) realCreateURL = (CreateURLFn)dlsym(RTLD_NEXT, "CGImageDestinationCreateWithURL");
  if (!realAddImage) realAddImage = (AddImageFn)dlsym(RTLD_NEXT, "CGImageDestinationAddImage");
  if (!realFinalize) realFinalize = (FinalizeFn)dlsym(RTLD_NEXT, "CGImageDestinationFinalize");
}
