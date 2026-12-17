// SPDX-License-Identifier: GPL-3.0-or-later

// ROUND17 Task B: the smallest CoreGraphics bitmap content test, alone.
// Creates an RGB colour space and two 128x128 32-bit bitmap contexts (RGBA and UIKit's BGRA
// order), fills them with a red 64x64 square on white, counts the pixels back, makes a CGImage
// from each, checks its size, draws it into a second context and counts the pixels again.
// Prints every return value and writes the same lines to /private/var/tmp/cgtest.log.
//   cgtest [W H]        default 128 x 128
#import <CoreGraphics/CoreGraphics.h>
#import <Foundation/Foundation.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static FILE* g_log;
static int g_fail;

static void out(NSString* fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  NSString* s = [[NSString alloc] initWithFormat:fmt arguments:ap];
  va_end(ap);
  printf("%s\n", s.UTF8String);
  fflush(stdout);
  if (g_log) {
    fprintf(g_log, "%s\n", s.UTF8String);
    fflush(g_log);
  }
}

// Counts the pixels of `ctx` that are the red word `red` (RGBA 0xff0000ff / BGRA 0xffff0000)
// and those that are white (0xffffffff); reports the first red pixel's (x, row) and the rows
// the red ones cover, so the coordinate orientation needs no assumption.
static void scan(CGContextRef ctx, uint32_t red, NSString* label) {
  const uint8_t* b = (const uint8_t*)CGBitmapContextGetData(ctx);
  size_t w = CGBitmapContextGetWidth(ctx), h = CGBitmapContextGetHeight(ctx);
  size_t bpr = CGBitmapContextGetBytesPerRow(ctx);
  size_t rn = 0, wn = 0, other = 0;
  long fx = -1, fy = -1, lo = -1, hi = -1;
  if (b) {
    for (size_t y = 0; y < h; ++y)
      for (size_t x = 0; x < w; ++x) {
        uint32_t v;
        memcpy(&v, b + y * bpr + x * 4, 4);
        if (v == red) {
          rn++;
          if (fx < 0) { fx = (long)x; fy = (long)y; }
          if (lo < 0) lo = (long)y;
          hi = (long)y;
        } else if (v == 0xffffffffu) {
          wn++;
        } else {
          other++;
        }
      }
  }
  out(@"TEST_CG_%@_SCAN red=%zu white=%zu other=%zu firstRed=(%ld,%ld) redRows=%ld..%ld data=%p",
      label, rn, wn, other, fx, fy, lo, hi, (void*)b);
  if (rn != 64 * 64 || wn != w * h - 64 * 64 || other != 0) {
    out(@"TEST_CG_%@_FAIL pixels red=%zu white=%zu other=%zu (want red 4096, white %zu)", label, rn, wn,
        other, w * h - 4096);
    g_fail++;
  }
}

static void pass(NSString* name, size_t w, size_t h, CGBitmapInfo info, uint32_t red) {
  CGColorSpaceRef space = CGColorSpaceCreateDeviceRGB();
  out(@"TEST_CG_%@_BEGIN width=%zu height=%zu bitsPerComponent=8 bytesPerRow=%zu colorSpace=%p bitmapInfo=%#x",
      name, w, h, w * 4, (void*)space, (unsigned)info);
  if (!space) {
    out(@"TEST_CG_%@_FAIL colorspace=NULL", name);
    g_fail++;
    return;
  }
  CGContextRef ctx = CGBitmapContextCreate(NULL, w, h, 8, w * 4, space, info);
  out(@"TEST_CG_%@_CTX ctx=%p", name, (void*)ctx);
  if (!ctx) {
    out(@"TEST_CG_%@_FAIL ctx=NULL", name);
    CGColorSpaceRelease(space);
    g_fail++;
    return;
  }
  out(@"TEST_CG_%@_PARAMS width=%zu height=%zu bitsPerComponent=%zu bytesPerRow=%zu colorSpace=%p bitmapInfo=%#x data=%p",
      name, CGBitmapContextGetWidth(ctx), CGBitmapContextGetHeight(ctx),
      CGBitmapContextGetBitsPerComponent(ctx), CGBitmapContextGetBytesPerRow(ctx),
      (void*)CGBitmapContextGetColorSpace(ctx), (unsigned)CGBitmapContextGetBitmapInfo(ctx),
      CGBitmapContextGetData(ctx));
  // White background, then a 64x64 red square at the origin.
  CGContextSetRGBFillColor(ctx, 1, 1, 1, 1);
  CGContextFillRect(ctx, CGRectMake(0, 0, w, h));
  CGContextSetRGBFillColor(ctx, 1, 0, 0, 1);
  CGContextFillRect(ctx, CGRectMake(0, 0, 64, 64));
  out(@"TEST_CG_%@_RED filled", name);
  scan(ctx, red, name);
  CGImageRef image = CGBitmapContextCreateImage(ctx);
  out(@"TEST_CG_%@_IMAGE image=%p width=%zu height=%zu bpc=%zu bpp=%zu bitmapInfo=%#x",
      name, (void*)image, image ? CGImageGetWidth(image) : 0, image ? CGImageGetHeight(image) : 0,
      image ? CGImageGetBitsPerComponent(image) : 0, image ? CGImageGetBitsPerPixel(image) : 0,
      image ? (unsigned)CGImageGetBitmapInfo(image) : 0);
  if (!image || CGImageGetWidth(image) != w || CGImageGetHeight(image) != h) {
    out(@"TEST_CG_%@_FAIL image", name);
    g_fail++;
    CGContextRelease(ctx);
    CGColorSpaceRelease(space);
    return;
  }
  // The image's pixels through an independent context (RGBA, premultiplied last).
  CGContextRef rctx = CGBitmapContextCreate(NULL, w, h, 8, w * 4, space,
                                            kCGImageAlphaPremultipliedLast | kCGBitmapByteOrder32Big);
  if (rctx) {
    CGContextSetRGBFillColor(rctx, 0, 0, 1, 1);
    CGContextFillRect(rctx, CGRectMake(0, 0, w, h));
    CGContextDrawImage(rctx, CGRectMake(0, 0, w, h), image);
    out(@"TEST_CG_%@_READBACK drew", name);
    scan(rctx, 0xff0000ffu, [NSString stringWithFormat:@"%@_READBACK", name]);
    CGContextRelease(rctx);
  } else {
    out(@"TEST_CG_%@_FAIL readback context NULL", name);
    g_fail++;
  }
  CGImageRelease(image);
  CGContextRelease(ctx);
  CGColorSpaceRelease(space);
  out(@"TEST_CG_%@_END", name);
}

int main(int argc, char** argv) {
  @autoreleasepool {
    size_t w = argc > 1 ? (size_t)atoi(argv[1]) : 128, h = argc > 2 ? (size_t)atoi(argv[2]) : 128;
    if (!w || !h) w = h = 128;
    g_log = fopen("/private/var/tmp/cgtest.log", "w");
    out(@"TEST_CG_BEGIN width=%zu height=%zu", w, h);
    pass(@"RGBA", w, h, kCGImageAlphaPremultipliedLast | kCGBitmapByteOrder32Big, 0xff0000ffu);
    pass(@"BGRA", w, h, kCGImageAlphaPremultipliedFirst | kCGBitmapByteOrder32Little, 0xffff0000u);
    out(@"TEST_CG_RESULT %@", g_fail ? @"FAIL" : @"OK");
    out(@"TEST_CG_END");
    if (g_log) fclose(g_log);
    return g_fail ? 1 : 0;
  }
}
