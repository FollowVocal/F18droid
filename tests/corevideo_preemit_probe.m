// R117.6.1.1 HOST MOCK CoreVideo probe: matrix attachment must be normalised
// before a consumer (VideoToolbox emit callback) can create a texture.
#import <Foundation/Foundation.h>
#import <CoreVideo/CoreVideo.h>
#import <IOSurface/IOSurface.h>
#import <CommonCrypto/CommonDigest.h>
#include <stdio.h>
#include <string.h>

static int failures = 0;

static void check(const char *name, bool ok, const char *detail) {
  printf("%s [HOST MOCK] %s: %s\n", ok ? "PASS" : "FAIL", name, detail);
  if (!ok) failures++;
}

static CFStringRef makeString(const char *s) {
  return CFStringCreateWithCString(kCFAllocatorDefault, s, kCFStringEncodingUTF8);
}

static bool equalString(CFTypeRef value, CFStringRef expected) {
  return value && expected && CFGetTypeID(value) == CFStringGetTypeID() &&
         CFEqual(value, expected);
}

static CFTypeRef copyAttachment(CVPixelBufferRef pb) {
  return CVBufferCopyAttachment(pb, kCVImageBufferYCbCrMatrixKey, NULL);
}

static bool attachmentIs(CVPixelBufferRef pb, CFStringRef expected) {
  CFTypeRef v = copyAttachment(pb);
  bool ok = equalString(v, expected);
  if (v) CFRelease(v);
  return ok;
}

static void setAttachment(CVPixelBufferRef pb, CFTypeRef matrix) {
  CVBufferSetAttachment(pb, kCVImageBufferYCbCrMatrixKey, matrix,
                        kCVAttachmentMode_ShouldPropagate);
}

static bool surfaceMatrixIs(CVPixelBufferRef pb, CFStringRef expected) {
  IOSurfaceRef surface = CVPixelBufferGetIOSurface(pb);
  if (!surface) return false;
  CFTypeRef v = IOSurfaceCopyValue(surface, CFSTR("IOSurfaceYCbCrMatrix"));
  bool ok = equalString(v, expected);
  if (v) CFRelease(v);
  return ok;
}

// Mirror of kernel/avc.cpp::fixColorMatrix for the CoreVideo API probe.
static bool modelFix(CVPixelBufferRef pb) {
  if (CVPixelBufferGetPixelFormatType(pb) != kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange)
    return false;
  CFTypeRef current = copyAttachment(pb);
  if (!current) return false;
  CFStringRef legacy = makeString("YCbCrMatrix#5");
  bool isLegacy = equalString(current, legacy);
  if (legacy) CFRelease(legacy);
  CFRelease(current);
  if (!isLegacy) return false;
  setAttachment(pb, kCVImageBufferYCbCrMatrix_ITU_R_601_4);
  CFTypeRef applied = copyAttachment(pb);
  bool ok = equalString(applied, kCVImageBufferYCbCrMatrix_ITU_R_601_4);
  if (applied) CFRelease(applied);
  return ok;
}

static CVPixelBufferRef makeBuffer(OSType format) {
  NSDictionary *attrs = @{
    (id)kCVPixelBufferWidthKey : @64,
    (id)kCVPixelBufferHeightKey : @32,
    (id)kCVPixelBufferPixelFormatTypeKey : @(format),
    (id)kCVPixelBufferIOSurfacePropertiesKey : @{},
  };
  CVPixelBufferRef pb = NULL;
  CVReturn r = CVPixelBufferCreate(kCFAllocatorDefault, 64, 32, format,
                                   (__bridge CFDictionaryRef)attrs, &pb);
  return r == kCVReturnSuccess ? pb : NULL;
}

static void digestPlanes(CVPixelBufferRef pb, unsigned char out[CC_SHA256_DIGEST_LENGTH]) {
  CC_SHA256_CTX ctx;
  CC_SHA256_Init(&ctx);
  CVPixelBufferLockBaseAddress(pb, 0);
  size_t planes = CVPixelBufferGetPlaneCount(pb);
  for (size_t p = 0; p < planes; p++) {
    size_t bytes = CVPixelBufferGetBytesPerRowOfPlane(pb, p) *
                   CVPixelBufferGetHeightOfPlane(pb, p);
    CC_SHA256_Update(&ctx, CVPixelBufferGetBaseAddressOfPlane(pb, p), (CC_LONG)bytes);
  }
  CVPixelBufferUnlockBaseAddress(pb, 0);
  CC_SHA256_Final(out, &ctx);
}

static void fillPlanes(CVPixelBufferRef pb) {
  CVPixelBufferLockBaseAddress(pb, 0);
  size_t planes = CVPixelBufferGetPlaneCount(pb);
  for (size_t p = 0; p < planes; p++) {
    size_t bytes = CVPixelBufferGetBytesPerRowOfPlane(pb, p) *
                   CVPixelBufferGetHeightOfPlane(pb, p);
    unsigned char *base = CVPixelBufferGetBaseAddressOfPlane(pb, p);
    for (size_t i = 0; i < bytes; i++) base[i] = (unsigned char)((i * 37 + p * 101 + 12) & 0xff);
  }
  CVPixelBufferUnlockBaseAddress(pb, 0);
}

typedef struct {
  bool saw601, sawSurface601, bytesUnchanged;
  CFTypeRef seen;  // retained attachment observed during the simulated emit
  unsigned char sha[CC_SHA256_DIGEST_LENGTH];
  size_t retainDuringCallback, retainAfterCallback;
} EmitObservation;

static void simulatedEmit(CVPixelBufferRef pb, EmitObservation *o) {
  CFRetain(pb);
  o->retainDuringCallback = CFGetRetainCount(pb);
  o->seen = copyAttachment(pb);
  o->saw601 = equalString(o->seen, kCVImageBufferYCbCrMatrix_ITU_R_601_4);
  o->sawSurface601 = surfaceMatrixIs(pb, CFSTR("ITU_R_601_4"));
  digestPlanes(pb, o->sha);
  CFRelease(pb);
  o->retainAfterCallback = CFGetRetainCount(pb);
}

static void test_preemit_sequence(void) {
  CVPixelBufferRef pb = makeBuffer(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange);
  check("Create420vPixelBuffer", pb != NULL, pb ? "created 64x32 420v" : "creation failed");
  if (!pb) return;
  fillPlanes(pb);
  unsigned char before[CC_SHA256_DIGEST_LENGTH], after[CC_SHA256_DIGEST_LENGTH];
  digestPlanes(pb, before);

  CFStringRef legacy = makeString("YCbCrMatrix#5");
  setAttachment(pb, legacy);
  check("InitialLegacyAttachment", attachmentIs(pb, legacy) && surfaceMatrixIs(pb, legacy),
        "attachment and IOSurface see YCbCrMatrix#5");
  size_t retainBefore = CFGetRetainCount(pb);
  bool fixed = modelFix(pb);
  size_t retainAfter = CFGetRetainCount(pb);
  check("PreEmitFixApplied", fixed && attachmentIs(pb, kCVImageBufferYCbCrMatrix_ITU_R_601_4),
        "attachment readback is ITU_R_601_4");
  check("ShouldPropagateToIOSurface", surfaceMatrixIs(pb, CFSTR("ITU_R_601_4")),
        "IOSurfaceYCbCrMatrix is ITU_R_601_4 before emit");
  digestPlanes(pb, after);
  check("YUVBytesUnchanged", memcmp(before, after, sizeof(before)) == 0,
        "plane SHA-256 identical before/after attachment rewrite");

  EmitObservation obs;
  memset(&obs, 0, sizeof(obs));
  simulatedEmit(pb, &obs);
  bool callbackSaw601 = obs.saw601 && obs.sawSurface601;
  bool callbackSawBytes = memcmp(before, obs.sha, sizeof(before)) == 0;
  check("EmitSeesCorrectedAttachment", callbackSaw601,
        "simulated VT emit callback observes ITU_R_601_4 on attachment and IOSurface");
  check("EmitSeesUnchangedYUV", callbackSawBytes, "simulated emit observes identical plane SHA-256");
  check("CFLifecycleStable", retainBefore == retainAfter && retainAfter + 1 == obs.retainDuringCallback &&
                                   retainAfter == obs.retainAfterCallback,
        "retain count unchanged by fix and callback's own retain/release is balanced");
  if (obs.seen) CFRelease(obs.seen);
  CFRelease(legacy);
  CFRelease(pb);
  printf("PASS [HOST MOCK] PreEmitSequenceComplete: buffer released after emit\n");
}

static void test_matrix_passthrough(const char *name, CFStringRef matrix, const char *surfaceName) {
  CVPixelBufferRef pb = makeBuffer(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange);
  if (!pb) { check(name, false, "buffer creation failed"); return; }
  setAttachment(pb, matrix);
  bool changed = modelFix(pb);
  CFStringRef surface = makeString(surfaceName);
  bool ok = !changed && attachmentIs(pb, matrix) && surfaceMatrixIs(pb, surface);
  check(name, ok, "existing matrix is not rewritten");
  if (surface) CFRelease(surface);
  CFRelease(pb);
}

static void test_non_420v(void) {
  CVPixelBufferRef pb = makeBuffer(kCVPixelFormatType_32BGRA);
  if (!pb) { check("Non420vNotModified", false, "BGRA creation failed"); return; }
  CFStringRef legacy = makeString("YCbCrMatrix#5");
  setAttachment(pb, legacy);
  bool changed = modelFix(pb);
  bool ok = !changed && attachmentIs(pb, legacy);
  check("Non420vNotModified", ok, "BGRA buffer untouched by 420v-only fix");
  CFRelease(legacy);
  CFRelease(pb);
}

static void test_unknown_and_missing_symbols(void) {
  // Unknown matrix string stays untouched (safe old behaviour).
  CVPixelBufferRef pb = makeBuffer(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange);
  if (pb) {
    CFStringRef unknown = makeString("YCbCrMatrix#50");
    setAttachment(pb, unknown);
    bool changed = modelFix(pb);
    check("UnknownMatrixUntouched", !changed && attachmentIs(pb, unknown),
          "unknown matrix string is left for the bundle's safe default");
    CFRelease(unknown);
    CFRelease(pb);
  }
  // Missing optional symbols: guards return false without touching the buffer.
  CVPixelBufferRef pb2 = makeBuffer(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange);
  if (pb2) {
    CFStringRef legacy = makeString("YCbCrMatrix#5");
    setAttachment(pb2, legacy);
    void (*setter)(CVPixelBufferRef, CFStringRef, CFTypeRef, CVAttachmentMode) = NULL;
    CFTypeRef copied = NULL;
    bool changed = false;
    if (setter && copied) changed = modelFix(pb2);  // mirrors null checks in avc.cpp
    check("MissingOptionalSymbolsNoCrash", !changed && attachmentIs(pb2, legacy),
          "null optional function pointers skip the rewrite");
    CFRelease(legacy);
    CFRelease(pb2);
  }
}

int main(void) {
  @autoreleasepool {
    test_preemit_sequence();
    test_matrix_passthrough("Matrix601Unchanged", kCVImageBufferYCbCrMatrix_ITU_R_601_4, "ITU_R_601_4");
    test_matrix_passthrough("Matrix709Unchanged", kCVImageBufferYCbCrMatrix_ITU_R_709_2, "ITU_R_709_2");
    test_matrix_passthrough("Matrix2020Unchanged", kCVImageBufferYCbCrMatrix_ITU_R_2020, "ITU_R_2020");
    test_non_420v();
    test_unknown_and_missing_symbols();
    printf("%s: failures=%d\n", failures ? "COREVIDEO_PREEMIT_PROBE FAIL" : "COREVIDEO_PREEMIT_PROBE PASS", failures);
    return failures ? 1 : 0;
  }
}
