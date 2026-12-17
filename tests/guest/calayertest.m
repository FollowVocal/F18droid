// SPDX-License-Identifier: GPL-3.0-or-later

// ROUND17 Task C: a pure CALayer visible-change test, alone (no CoreGraphics bitmap, no text,
// no images): a window with a fixed-size CALayer, red -> green -> moved, each through its own
// CATransaction commit, seconds apart so the transactions are told apart. Written to stdout
// and /private/var/tmp/calayertest.log; markers TEST_CA_BEGIN / TEST_CA_RED / TEST_CA_GREEN /
// TEST_CA_MOVE / TEST_CA_END.
// It is meant to run as a job of the booted system (in its WindowServer's world), e.g. through
// a temporary launchd job; see ios18-audit/round17/TEST-PLAN.md. Where no screen or window
// can be had, it says so and exits without pretending.
#import <UIKit/UIKit.h>
#import <QuartzCore/QuartzCore.h>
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

int main(int argc, char** argv) {
  @autoreleasepool {
    g_log = fopen("/private/var/tmp/calayertest.log", "w");
    out(@"TEST_CA_BEGIN pid=%d", (int)getpid());
    const int delay = argc > 1 ? atoi(argv[1]) : 0;
    if (delay > 0) {
      out(@"DELAY %d s (waiting for the WindowServer)", delay);
      sleep((unsigned)delay);
    }
    // Can this process see a screen at all?
    UIScreen* screen = nil;
    @try {
      screen = [UIScreen mainScreen];
    } @catch (NSException* e) {
      out(@"TEST_CA_SCREEN_EXCEPTION %@: %@", e.name, e.reason);
    }
    out(@"TEST_CA_SCREEN screen=%p screens=%lu", (__bridge void*)screen,
        (unsigned long)([UIScreen screens] ? [[UIScreen screens] count] : 0));
    if (!screen) {
      out(@"TEST_CA_FAIL no screen (this process has no UI connection)");
      out(@"TEST_CA_END");
      if (g_log) fclose(g_log);
      return 2;
    }
    CGRect bounds = screen.bounds;
    out(@"TEST_CA_SCREEN_GEOM bounds=%@ scale=%.2f nativeBounds=%@", NSStringFromCGRect(bounds), screen.scale,
        NSStringFromCGRect(screen.nativeBounds));

    UIWindow* win = nil;
    CALayer* layer = nil;
    @try {
      win = [[UIWindow alloc] initWithFrame:bounds];
      // Above the boot overlay (BKDisplayRenderOverlayAppleLogo, level 2999), so an unhidden
      // window would be seen if the WindowServer composited it.
      win.windowLevel = 5000;
      win.backgroundColor = [UIColor colorWithRed:1 green:1 blue:1 alpha:1];
      CALayer* root = win.layer;
      layer = [CALayer layer];
      layer.frame = CGRectMake(60, 60, 180, 180);
      layer.backgroundColor = [UIColor colorWithRed:1 green:0 blue:0 alpha:1].CGColor;
      [root addSublayer:layer];
      win.hidden = NO;
      out(@"TEST_CA_OBJECTS window=%p window.layer=%p layer=%p hidden=%d level=%.0f frame=%@",
          (__bridge void*)win, (__bridge void*)root, (__bridge void*)layer, (int)win.hidden, (double)win.windowLevel,
          NSStringFromCGRect(layer.frame));
    } @catch (NSException* e) {
      out(@"TEST_CA_WINDOW_EXCEPTION %@: %@", e.name, e.reason);
    }
    if (!win || !layer || !win.layer) {
      out(@"TEST_CA_FAIL window or layer not made");
      out(@"TEST_CA_END");
      if (g_log) fclose(g_log);
      return 3;
    }
    // The layer's render context, if the framework will say (read-only inspection).
    for (NSString* key in @[@"context", @"contextId"]) {
      @try {
        id v = [layer valueForKey:key];
        out(@"TEST_CA_LAYER_%@ %@", key, v ? [v description] : @"(nil)");
      } @catch (NSException* e) {
        out(@"TEST_CA_LAYER_%@ (exception %@)", key, e.name);
      }
    }
    @try {
      out(@"TEST_CA_APP sharedApplication=%p", (__bridge void*)[UIApplication sharedApplication]);
    } @catch (NSException* e) {
      out(@"TEST_CA_APP_EXCEPTION %@", e.name);
    }

    // 1. red, committed on its own.
    @try {
      [CATransaction begin];
      [CATransaction setDisableActions:YES];
      layer.backgroundColor = [UIColor colorWithRed:1 green:0 blue:0 alpha:1].CGColor;
      [CATransaction commit];
      [CATransaction flush];
      out(@"TEST_CA_RED committed");
    } @catch (NSException* e) {
      out(@"TEST_CA_RED_EXCEPTION %@: %@", e.name, e.reason);
    }
    sleep(3);

    // 2. green, committed on its own.
    @try {
      [CATransaction begin];
      [CATransaction setDisableActions:YES];
      layer.backgroundColor = [UIColor colorWithRed:0 green:1 blue:0 alpha:1].CGColor;
      [CATransaction commit];
      [CATransaction flush];
      out(@"TEST_CA_GREEN committed");
    } @catch (NSException* e) {
      out(@"TEST_CA_GREEN_EXCEPTION %@: %@", e.name, e.reason);
    }
    sleep(3);

    // 3. moved, committed on its own.
    @try {
      [CATransaction begin];
      [CATransaction setDisableActions:YES];
      layer.position = CGPointMake(bounds.size.width - 180, bounds.size.height - 180);
      [CATransaction commit];
      [CATransaction flush];
      out(@"TEST_CA_MOVE committed");
    } @catch (NSException* e) {
      out(@"TEST_CA_MOVE_EXCEPTION %@: %@", e.name, e.reason);
    }
    sleep(3);

    out(@"TEST_CA_END window=%p", (__bridge void*)win);
    if (g_log) fclose(g_log);
    return 0;
  }
}
