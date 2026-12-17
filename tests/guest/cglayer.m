// SPDX-License-Identifier: GPL-3.0-or-later

// ROUND17 Task D: CoreGraphics + CALayer together. Makes a red 64x64 CGImage in a bitmap
// context (RGBA, premultiplied last), sets it as a CALayer's contents, commits; then makes a
// green CGImage, replaces contents, commits. Markers TEST_CG_LAYER_BEGIN / TEST_CG_LAYER_RED /
// TEST_CG_LAYER_GREEN / TEST_CG_LAYER_END; stdout and /private/var/tmp/cglayer.log.
// Runs like calayertest.m: as a job of the booted system, or wherever a screen is.
#import <UIKit/UIKit.h>
#import <QuartzCore/QuartzCore.h>
#import <CoreGraphics/CoreGraphics.h>
#import <Foundation/Foundation.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

static FILE* g_log;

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

// A 64x64 RGBA (premultiplied last) CGImage of one colour. NULL and a line saying why on
// failure.
static CGImageRef solid_image(CGFloat r, CGFloat g, CGFloat b, const char* name) {
  CGColorSpaceRef space = CGColorSpaceCreateDeviceRGB();
  CGContextRef ctx = CGBitmapContextCreate(NULL, 64, 64, 8, 64 * 4, space,
                                           kCGImageAlphaPremultipliedLast | kCGBitmapByteOrder32Big);
  out(@"TEST_CG_LAYER_IMAGE_%@ space=%p ctx=%p", @(name), (void*)space, (void*)ctx);
  CGImageRef image = NULL;
  if (ctx) {
    CGContextSetRGBFillColor(ctx, r, g, b, 1);
    CGContextFillRect(ctx, CGRectMake(0, 0, 64, 64));
    image = CGBitmapContextCreateImage(ctx);
    const uint8_t* px = (const uint8_t*)CGBitmapContextGetData(ctx);
    size_t bpr = CGBitmapContextGetBytesPerRow(ctx);
    out(@"TEST_CG_LAYER_PIXEL_%@ %u %u %u %u", @(name), px ? px[0] : 0, px ? px[1] : 0,
        px ? px[2] : 0, px ? px[bpr * 63 + 3] : 0);
    CGContextRelease(ctx);
  }
  if (space) CGColorSpaceRelease(space);
  out(@"TEST_CG_LAYER_IMAGE_%@ image=%p width=%zu height=%zu", @(name), (void*)image,
      image ? CGImageGetWidth(image) : 0, image ? CGImageGetHeight(image) : 0);
  return image;
}

int main(int argc, char** argv) {
  @autoreleasepool {
    g_log = fopen("/private/var/tmp/cglayer.log", "w");
    out(@"TEST_CG_LAYER_BEGIN pid=%d", (int)getpid());
    const int delay = argc > 1 ? atoi(argv[1]) : 0;
    if (delay > 0) {
      out(@"DELAY %d s (waiting for the WindowServer)", delay);
      sleep((unsigned)delay);
    }
    UIScreen* screen = nil;
    @try {
      screen = [UIScreen mainScreen];
    } @catch (NSException* e) {
      out(@"TEST_CG_LAYER_SCREEN_EXCEPTION %@: %@", e.name, e.reason);
    }
    out(@"TEST_CG_LAYER_SCREEN screen=%p", (__bridge void*)screen);
    if (!screen) {
      out(@"TEST_CG_LAYER_FAIL no screen (this process has no UI connection)");
      out(@"TEST_CG_LAYER_END");
      if (g_log) fclose(g_log);
      return 2;
    }
    CGRect bounds = screen.bounds;
    UIWindow* win = nil;
    CALayer* layer = nil;
    @try {
      win = [[UIWindow alloc] initWithFrame:bounds];
      win.windowLevel = 5000;
      win.backgroundColor = [UIColor colorWithRed:1 green:1 blue:1 alpha:1];
      layer = [CALayer layer];
      layer.frame = CGRectMake(100, 100, 128, 128);
      layer.contentsGravity = kCAGravityResize;
      [win.layer addSublayer:layer];
      win.hidden = NO;
      out(@"TEST_CG_LAYER_OBJECTS window=%p layer=%p hidden=%d frame=%@", (__bridge void*)win, (__bridge void*)layer,
          (int)win.hidden, NSStringFromCGRect(layer.frame));
    } @catch (NSException* e) {
      out(@"TEST_CG_LAYER_WINDOW_EXCEPTION %@: %@", e.name, e.reason);
    }
    if (!win || !layer || !win.layer) {
      out(@"TEST_CG_LAYER_FAIL window or layer not made");
      out(@"TEST_CG_LAYER_END");
      if (g_log) fclose(g_log);
      return 3;
    }

    CGImageRef red = solid_image(1, 0, 0, "RED");
    if (!red) {
      out(@"TEST_CG_LAYER_FAIL red image NULL");
      out(@"TEST_CG_LAYER_END");
      if (g_log) fclose(g_log);
      return 4;
    }
    @try {
      [CATransaction begin];
      [CATransaction setDisableActions:YES];
      layer.contents = (__bridge id)red;
      [CATransaction commit];
      [CATransaction flush];
      out(@"TEST_CG_LAYER_RED committed contents=%p", (__bridge void*)layer.contents);
    } @catch (NSException* e) {
      out(@"TEST_CG_LAYER_RED_EXCEPTION %@: %@", e.name, e.reason);
    }
    sleep(3);

    CGImageRef green = solid_image(0, 1, 0, "GREEN");
    if (!green) {
      out(@"TEST_CG_LAYER_FAIL green image NULL");
      CGImageRelease(red);
      out(@"TEST_CG_LAYER_END");
      if (g_log) fclose(g_log);
      return 5;
    }
    @try {
      [CATransaction begin];
      [CATransaction setDisableActions:YES];
      layer.contents = (__bridge id)green;
      [CATransaction commit];
      [CATransaction flush];
      out(@"TEST_CG_LAYER_GREEN committed contents=%p", (__bridge void*)layer.contents);
    } @catch (NSException* e) {
      out(@"TEST_CG_LAYER_GREEN_EXCEPTION %@: %@", e.name, e.reason);
    }
    sleep(3);

    out(@"TEST_CG_LAYER_END window=%p red=%p green=%p", (__bridge void*)win, (void*)red, (void*)green);
    CGImageRelease(green);
    CGImageRelease(red);
    if (g_log) fclose(g_log);
    return 0;
  }
}
