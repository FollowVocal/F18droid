// SPDX-License-Identifier: GPL-3.0-or-later
// Generic Guest HEIF still bridge: CGImage -> 420v via VTPixelTransferSession -> Host StillHeifEncoder.
#import <CoreFoundation/CoreFoundation.h>
#import <CoreGraphics/CoreGraphics.h>
#import <CoreVideo/CoreVideo.h>
#import <VideoToolbox/VideoToolbox.h>
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#define IHF_MAGIC 0x49484631u
#define IHF_MAX_OUT (64u * 1024u * 1024u)

static void set_err(char *buf, size_t len, const char *fmt, ...) {
  if (!buf || !len) return;
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(buf, len, fmt, ap);
  va_end(ap);
}

static int write_all(int fd, const uint8_t *p, size_t n) {
  while (n) {
    ssize_t r = send(fd, p, n, 0);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) return -1;
    p += r; n -= (size_t)r;
  }
  return 0;
}

static int read_all(int fd, uint8_t *p, size_t n) {
  while (n) {
    ssize_t r = read(fd, p, n);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) return -1;
    p += r; n -= (size_t)r;
  }
  return 0;
}

CFDataRef __attribute__((visibility("default"), cf_returns_retained))
IDroidHeifEncodeCGImage(CGImageRef image, double quality, int degrees, char *errBuf, size_t errLen) {
  if (!image) { set_err(errBuf, errLen, "nil image"); return NULL; }
  size_t w0 = CGImageGetWidth(image), h0 = CGImageGetHeight(image);
  int w = (int)(w0 & ~1u), h = (int)(h0 & ~1u);
  if (w < 32 || h < 32 || w > 8192 || h > 8192) {
    set_err(errBuf, errLen, "unsupported size %zux%zu", w0, h0);
    return NULL;
  }
  if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) {
    set_err(errBuf, errLen, "invalid degrees %d", degrees);
    return NULL;
  }

  NSDictionary *bgraAttrs = @{
    (id)kCVPixelBufferPixelFormatTypeKey : @(kCVPixelFormatType_32BGRA),
    (id)kCVPixelBufferWidthKey : @(w), (id)kCVPixelBufferHeightKey : @(h),
    (id)kCVPixelBufferIOSurfacePropertiesKey : @{}
  };
  CVPixelBufferRef bgra = NULL;
  CVReturn cvRet = CVPixelBufferCreate(kCFAllocatorDefault, w, h, kCVPixelFormatType_32BGRA,
                                       (__bridge CFDictionaryRef)bgraAttrs, &bgra);
  if (cvRet != kCVReturnSuccess || !bgra) {
    set_err(errBuf, errLen, "BGRA CVPixelBufferCreate failed %d", (int)cvRet);
    return NULL;
  }
  if (CVPixelBufferLockBaseAddress(bgra, 0) != 0) {
    CVPixelBufferRelease(bgra);
    set_err(errBuf, errLen, "BGRA lock failed");
    return NULL;
  }
  CGColorSpaceRef cs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
  CGContextRef ctx = CGBitmapContextCreate(CVPixelBufferGetBaseAddress(bgra), w, h, 8,
                                           CVPixelBufferGetBytesPerRow(bgra), cs,
                                           kCGImageAlphaPremultipliedFirst | kCGBitmapByteOrder32Little);
  CGColorSpaceRelease(cs);
  if (!ctx) {
    CVPixelBufferUnlockBaseAddress(bgra, 0);
    CVPixelBufferRelease(bgra);
    set_err(errBuf, errLen, "CGBitmapContextCreate failed");
    return NULL;
  }
  CGContextSetInterpolationQuality(ctx, kCGInterpolationHigh);
  CGContextDrawImage(ctx, CGRectMake(0, 0, w, h), image);
  CGContextRelease(ctx);
  CVPixelBufferUnlockBaseAddress(bgra, 0);

  VTPixelTransferSessionRef ts = NULL;
  OSStatus csStatus = VTPixelTransferSessionCreate(kCFAllocatorDefault, &ts);
  if (csStatus != 0 || !ts) {
    CVPixelBufferRelease(bgra);
    set_err(errBuf, errLen, "VTPixelTransferSessionCreate failed %d", (int)csStatus);
    return NULL;
  }
  CVPixelBufferRef nv12Buf = NULL;
  cvRet = CVPixelBufferCreate(kCFAllocatorDefault, w, h, kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
                              (__bridge CFDictionaryRef)@{ (id)kCVPixelBufferIOSurfacePropertiesKey : @{} }, &nv12Buf);
  OSStatus tr = (cvRet == kCVReturnSuccess && nv12Buf)
      ? VTPixelTransferSessionTransferImage(ts, bgra, nv12Buf) : -1;
  VTPixelTransferSessionInvalidate(ts);
  CFRelease(ts);
  CVPixelBufferRelease(bgra);
  if (tr != 0 || !nv12Buf) {
    if (nv12Buf) CVPixelBufferRelease(nv12Buf);
    set_err(errBuf, errLen, "VTPixelTransfer BGRA->420v failed %d", (int)tr);
    return NULL;
  }

  size_t total = (size_t)w * (size_t)h * 3 / 2;
  uint8_t *nv12 = (uint8_t *)malloc(total);
  if (!nv12) {
    CVPixelBufferRelease(nv12Buf);
    set_err(errBuf, errLen, "out of memory");
    return NULL;
  }
  if (CVPixelBufferLockBaseAddress(nv12Buf, kCVPixelBufferLock_ReadOnly) != 0) {
    free(nv12);
    CVPixelBufferRelease(nv12Buf);
    set_err(errBuf, errLen, "NV12 lock failed");
    return NULL;
  }
  const uint8_t *p0 = CVPixelBufferGetBaseAddressOfPlane(nv12Buf, 0);
  size_t s0 = CVPixelBufferGetBytesPerRowOfPlane(nv12Buf, 0);
  const uint8_t *p1 = CVPixelBufferGetBaseAddressOfPlane(nv12Buf, 1);
  size_t s1 = CVPixelBufferGetBytesPerRowOfPlane(nv12Buf, 1);
  uint8_t *dst = nv12;
  for (int y = 0; y < h; ++y) { memcpy(dst, p0 + (size_t)y * s0, w); dst += w; }
  for (int y = 0; y < h / 2; ++y) { memcpy(dst, p1 + (size_t)y * s1, w); dst += w; }
  CVPixelBufferUnlockBaseAddress(nv12Buf, kCVPixelBufferLock_ReadOnly);
  CVPixelBufferRelease(nv12Buf);

  int fd = open("/dev/idroid-heif-encoder", O_RDWR | O_CLOEXEC);
  if (fd < 0) {
    free(nv12);
    set_err(errBuf, errLen, "open /dev/idroid-heif-encoder failed errno=%d", errno);
    return NULL;
  }
  int one = 1;
  setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
  struct timeval tv = {45, 0};
  setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
  setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

  uint32_t hdr[5] = { htonl(IHF_MAGIC), htonl((uint32_t)w), htonl((uint32_t)h),
                      htonl(quality <= 0 ? 90 : (quality > 100 ? 100 : (uint32_t)quality)), htonl((uint32_t)degrees) };
  int ok = write_all(fd, (const uint8_t *)hdr, sizeof(hdr)) == 0 &&
           write_all(fd, nv12, total) == 0;
  free(nv12);

  uint8_t resp[16];
  if (!ok || read_all(fd, resp, 16) != 0) {
    close(fd);
    set_err(errBuf, errLen, "bridge socket transport failed");
    return NULL;
  }
  uint32_t st = ntohl(*(uint32_t *)(resp + 0));
  uint32_t outW = ntohl(*(uint32_t *)(resp + 4));
  uint32_t outH = ntohl(*(uint32_t *)(resp + 8));
  uint32_t cnt = ntohl(*(uint32_t *)(resp + 12));
  if (st != 0 || cnt < 16 || cnt > IHF_MAX_OUT) {
    uint32_t cap = cnt > 4096 ? 4096 : cnt;
    char msg[4097];
    memset(msg, 0, sizeof(msg));
    if (cap && read_all(fd, (uint8_t *)msg, cap) != 0) strcpy(msg, "read error detail failed");
    close(fd);
    set_err(errBuf, errLen, "host bridge error code=%u: %s", st, msg);
    return NULL;
  }
  uint8_t *data = (uint8_t *)malloc(cnt);
  if (!data) {
    close(fd);
    set_err(errBuf, errLen, "out of memory for HEIC");
    return NULL;
  }
  if (read_all(fd, data, cnt) != 0) {
    free(data);
    close(fd);
    set_err(errBuf, errLen, "read HEIC bytes failed");
    return NULL;
  }
  close(fd);
  if (memcmp(data + 4, "ftyp", 4) != 0) {
    free(data);
    set_err(errBuf, errLen, "response missing ftyp box (decoded dims %ux%u)", outW, outH);
    return NULL;
  }
  CFDataRef result = CFDataCreate(kCFAllocatorDefault, data, cnt);
  free(data);
  if (!result) set_err(errBuf, errLen, "CFDataCreate failed");
  return result;
}
