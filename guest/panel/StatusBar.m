// SPDX-License-Identifier: GPL-3.0-or-later
#import <Foundation/Foundation.h>
#import <UIKit/UIKit.h>
#import <objc/message.h>
#import <objc/runtime.h>
#include <dlfcn.h>
#include <stdbool.h>
#include "ApertureGeometry.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

// Observed in SpringBoard on 24B156. The fixed-notch provider knows the iPhones' own screens
// and returns Nil for any other, such as 780x1688 at 2x or 1080x2400 at 3x, which leaves a bar
// without a clock. Give such a screen a bar in the proportions of the 402 point wide iPhones
// with the small island, at whatever width it has: its clock and battery sit in the middle of
// what the island leaves on their side.
//
// Where the panel has a camera hole in its middle, IDROID_CAMERA_HOLE is "centre,width,height",
// in points, the centre from the top. The bar is level with the hole then, also on a phone given
// a Dynamic Island, and the island grows out of the hole as an iPhone's does out of its sensors.
struct Box { double x, y, width, height; };
static const double kWidth = 402, kIsland = 95, kCentre = 74.5, kFont = 16;
static Class (*originalProvider)(id, SEL, id, id);
static struct Box (*originalNotch)(id, SEL);
static double (*originalLeading)(id, SEL), (*originalTrailing)(id, SEL);
static Class split, islandBar;
static bool besideIsland;
static double across;  // points across a screen without a type of its own; 0: it has one
static double line;    // the camera hole's centre, or 0
static double holeWidth, holeHeight;
static double areaScale;  // pixels of a point

// The running SpringBoard reloads its hole when this file's stat changes; a missing or
// malformed file leaves the last good geometry alone. Written atomically by PanelView.
static const char *const kHoleFile =
    "/private/var/mobile/Library/Preferences/.idroid-camera-hole";
static bool holeFileKnown;
static off_t holeFileSize;
static time_t holeFileSec;
static long holeFileNsec;
static void refreshHole(void);

static bool ours(id provider) { return across > 0 && object_getClass(provider) == split; }

static Class ourProvider(id screen) {
  struct Box r = ((struct Box (*)(id, SEL))objc_msgSend)(screen, sel_registerName("bounds"));
  across = r.width < r.height ? r.width : r.height;
  areaScale = ((double (*)(id, SEL))objc_msgSend)(screen, sel_registerName("scale"));
  return split;
}

static bool hasIsland(void) {
  bool (*answer)(id) = (bool (*)(id))dlsym(RTLD_DEFAULT, "MGGetBoolAnswer");
  return answer && answer(@"DeviceSupportsDynamicIsland");
}

static Class provider(id self, SEL cmd, id screen, id info) {
  refreshHole();
  besideIsland = line > 0 && islandBar && hasIsland();
  if (besideIsland) return ourProvider(screen), islandBar;
  // An iPhone's own notch is not level with the hole.
  if (line > 0 && !hasIsland()) return ourProvider(screen);
  return originalProvider(self, cmd, screen, info) ?: ourProvider(screen);
}

// The items are centred 7.74 points above the bottom of the notch.
static struct Box notch(id self, SEL cmd) {
  refreshHole();
  struct Box r = originalNotch(self, cmd);
  if (line <= 0 || !ours(self)) return r;
  double width = kIsland * across / kWidth;
  return (struct Box){(across - width) / 2, 0, width, (line > 0 ? line : 24) + 7.74};
}

static double leading(id self, SEL cmd) {
  refreshHole();
  return line > 0 && ours(self) ? kCentre * across / kWidth : originalLeading(self, cmd);
}

static double trailing(id self, SEL cmd) {
  refreshHole();
  return line > 0 && ours(self) ? kCentre * across / kWidth : originalTrailing(self, cmd);
}

static double fontSize(id self, SEL cmd) { return across > 0 ? kFont * across / kWidth : 15; }

// SpringBoard lays the island out from the size of the sensors in it and their distance from
// the top of the screen, and knows both for each iPhone. Here the sensors are the camera hole:
// centre the small island on it, in the proportions of this screen. A hole near the edge makes
// the island flatter, one that is too large for it makes it larger.
struct Extent { double width, height; };
struct Insets { double top, leading, bottom, trailing; };
static struct Extent (*originalSensors)(id, SEL);
static struct Insets (*originalInsets)(id, SEL);

static double sensorScale(id self) {
  (void)self;
  return UIScreen.mainScreen ? UIScreen.mainScreen.scale : 0;
}

static struct Extent island(double wide, double scale) {
  double width = fmax(kIsland * wide / kWidth, holeWidth + 4 * kGap);
  double height = apertureHeight(kHeight * wide / kWidth, line, holeHeight, scale);
  // An even number of pixels has a middle on the pixels of a screen that has one too.
  return (struct Extent){__builtin_round(width * scale / 2) * 2 / scale,
                         height};
}

static double contentScale = 1;  // of what the island shows, to its own size

static void refreshHole(void) {
  struct stat st;
  if (stat(kHoleFile, &st) != 0 || !S_ISREG(st.st_mode)) return;
  if (holeFileKnown && st.st_size == holeFileSize && st.st_mtimespec.tv_sec == holeFileSec &&
      st.st_mtimespec.tv_nsec == holeFileNsec) return;
  FILE *f = fopen(kHoleFile, "r");
  if (!f) return;
  char buf[128];
  size_t n = fread(buf, 1, sizeof(buf) - 1, f);
  fclose(f);
  buf[n] = '\0';
  char *s = buf;
  while (*s == ' ' || *s == '\t' || *s == '\r' || *s == '\n') ++s;
  size_t len = strlen(s);
  while (len > 0 && (s[len - 1] == ' ' || s[len - 1] == '\t' || s[len - 1] == '\r' ||
                     s[len - 1] == '\n')) s[--len] = '\0';
  double hole[3];
  int state = apertureParseHoleState(s, hole);
  if (state < 0) return;  // corrupt: keep the last good geometry
  if (state == 0) {
    line = holeWidth = holeHeight = 0;
    contentScale = 1;
  } else {
    line = hole[0];
    holeWidth = hole[1];
    holeHeight = hole[2];
  }
  holeFileKnown = true;
  holeFileSize = st.st_size;
  holeFileSec = st.st_mtimespec.tv_sec;
  holeFileNsec = st.st_mtimespec.tv_nsec;
}

static struct Extent sensors(id self, SEL cmd) {
  refreshHole();
  if (line <= 0) return originalSensors(self, cmd);
  // iOS 18.6.2's SBUISystemApertureLayoutMetrics does not expose the _deviceNativeScreenSizeInPoints /
  // _deviceMainScreenScale methods of the build upstream targeted; the main screen carries the
  // same native points and scale in SpringBoard.
  CGSize points = UIScreen.mainScreen ? UIScreen.mainScreen.bounds.size
                                      : CGSizeMake(0, 0);
  double scale = sensorScale(self), wide = points.width < points.height ? points.width : points.height;
  if (!(scale > 0 && wide > 0)) return originalSensors(self, cmd);
  struct Extent size = island(wide, scale);
  contentScale = fmin(1, size.height / kHeight);
  return size;
}

static struct Insets insets(id self, SEL cmd) {
  struct Insets i = originalInsets(self, cmd);
  refreshHole();
  if (line <= 0) return i;
  double scale = sensorScale(self);
  double top = line - sensors(self, sel_registerName("sensorRegionSize")).height / 2;
  if (scale > 0) i.top = top > 0 ? __builtin_round(top * scale) / scale : 0;
  return i;
}

// With nothing in it the island is the hole itself: that is where it comes from and goes to.
// What starts at the island, such as pulling down Search, keeps the whole island's place. So
// does the idle pill where SpringBoard is to draw it (--dynamic-island always).
static struct Box (*originalFrame)(id, SEL, struct Box);

static struct Box sensorFrame(id self, SEL cmd, struct Box bounds) {
  struct Box r = originalFrame(self, cmd, bounds);
  refreshHole();
  if (line <= 0) return r;
  static signed char pill = -1;
  if (pill < 0) {
    id defaults = ((id (*)(id, SEL))objc_msgSend)((id)objc_lookUpClass("NSUserDefaults"), sel_registerName("standardUserDefaults"));
    pill = ((BOOL (*)(id, SEL, id))objc_msgSend)(defaults, sel_registerName("boolForKey:"), @"SBAlwaysRenderSystemApertureFillOnGPU");
  }
  if (pill || ((id (*)(id, SEL))objc_msgSend)(self, sel_registerName("_currentFirstElement"))) return r;
  return (struct Box){r.x + (r.width - holeWidth) / 2, line - holeHeight / 2, holeWidth, holeHeight};
}

// What an activity shows at the sides of the island is drawn for an island of the full height, so
// it shrinks with the island. The card the island opens into keeps its own size.
struct Transform { double m[16]; };
static void (*originalContent)(id, SEL);

static void content(id self, SEL cmd) {
  originalContent(self, cmd);
  refreshHole();
  if (line <= 0) return;
  id element = ((id (*)(id, SEL))objc_msgSend)(self, sel_registerName("elementView"));
  BOOL card = element && ((id (*)(id, SEL))objc_msgSend)(element, sel_registerName("customTransformView")) == self;
  double by = apertureContentScale(contentScale, card);
  struct Transform t = {{by, 0, 0, 0, 0, by, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1}};
  id layer = ((id (*)(id, SEL))objc_msgSend)(self, sel_registerName("layer"));
  ((void (*)(id, SEL, struct Transform))objc_msgSend)(layer, sel_registerName("setSublayerTransform:"), t);
}

// The bar beside the island, and its place when the island grows, come from the screen's
// exclusion area, the only shape that is at the top of the screen and away from its sides.
static struct Box (*originalArea)(id, SEL);

static struct Box area(id self, SEL cmd) {
  struct Box r = originalArea(self, cmd);
  refreshHole();
  if (line <= 0 || !besideIsland || !(r.x > 0) || r.width < r.height || r.y + r.height > 80) return r;
  struct Extent size = island(across, areaScale);
  // The items are centred 3.4 points above the middle of the area.
  return (struct Box){(across - size.width) / 2, line + 3.4 - size.height / 2, size.width, size.height};
}

static bool returns(Class cls, const char *name, const char *type) {
  Method m = class_getInstanceMethod(cls, sel_registerName(name));
  return m && !strcmp(method_getTypeEncoding(m), type);
}

static void *replace(Class cls, const char *name, void *with) {
  return (void *)method_setImplementation(class_getInstanceMethod(cls, sel_registerName(name)), (IMP)with);
}

__attribute__((constructor)) static void installStatusBar(void) {
  Class fixed = objc_lookUpClass("STUIStatusBarVisualProvider_FixedSplit");
  split = objc_lookUpClass("STUIStatusBarVisualProvider_Split1170_Wide");
  const char *select = "visualProviderSubclassForScreen:visualProviderInfo:";
  if (!fixed || !split || !returns(object_getClass(fixed), select, "#32@0:8@16@24") ||
      !returns(fixed, "notchRect", "{CGRect={CGPoint=dd}{CGSize=dd}}16@0:8") ||
      !returns(fixed, "leadingCenteringEdgeInset", "d16@0:8") ||
      !returns(fixed, "trailingCenteringEdgeInset", "d16@0:8") ||
      !returns(object_getClass(split), "baseFontSize", "d16@0:8")) return;
  double hole[3];
  if (apertureReadHole(getenv("IDROID_CAMERA_HOLE"), hole)) {
    line = hole[0];
    holeWidth = hole[1];
    holeHeight = hole[2];
  }
  refreshHole();  // the Host may already have published the current layout
  originalNotch = replace(fixed, "notchRect", notch);
  originalLeading = replace(fixed, "leadingCenteringEdgeInset", leading);
  originalTrailing = replace(fixed, "trailingCenteringEdgeInset", trailing);
  class_addMethod(object_getClass(split), sel_registerName("baseFontSize"), (IMP)fontSize, "d16@0:8");
  originalProvider = replace(object_getClass(fixed), select, provider);
  // Install the Dynamic Island hooks even when there is no hole at boot: a later layout
  // change may publish one, and every hook delegates to the original while line <= 0.
  Class island = objc_lookUpClass("STUIStatusBarVisualProvider_DynamicSplitMediumSmallIsland");
  if (!island) island = objc_lookUpClass("STUIStatusBarVisualProvider_DynamicSplitMedium");
  if (!island) island = objc_lookUpClass("STUIStatusBarVisualProvider_DynamicSplit");
  Class shape = objc_lookUpClass("UISDisplaySingleRectShape");
  if (island && shape && returns(object_getClass(island), "baseFontSize", "d16@0:8") &&
      returns(shape, "rect", "{CGRect={CGPoint=dd}{CGSize=dd}}16@0:8")) {
    islandBar = island;
    originalArea = replace(shape, "rect", area);
    class_replaceMethod(object_getClass(island), sel_registerName("baseFontSize"), (IMP)fontSize, "d16@0:8");
  }
  Class metrics = objc_lookUpClass("SBUISystemApertureLayoutMetrics");
  Class controller = objc_lookUpClass("SBSystemApertureViewController");
  if (!metrics || !controller ||
      !returns(metrics, "sensorRegionSize", "{CGSize=dd}16@0:8") ||
      !returns(metrics, "minimumScreenEdgeInsets", "{NSDirectionalEdgeInsets=dddd}16@0:8") ||
      !returns(controller, "_currentFirstElement", "@16@0:8") ||
      !returns(controller, "_frameForSensorRegionInBounds:",
               "{CGRect={CGPoint=dd}{CGSize=dd}}48@0:8{CGRect={CGPoint=dd}{CGSize=dd}}16")) return;
  originalFrame = replace(controller, "_frameForSensorRegionInBounds:", sensorFrame);
  originalSensors = replace(metrics, "sensorRegionSize", sensors);
  originalInsets = replace(metrics, "minimumScreenEdgeInsets", insets);
  Class side = objc_lookUpClass("_SAUIProvidedViewContainerView"), element = objc_lookUpClass("SAUIElementView");
  if (side && element && returns(side, "layoutSubviews", "v16@0:8") && returns(side, "elementView", "@16@0:8") &&
      returns(element, "customTransformView", "@16@0:8"))
    originalContent = replace(side, "layoutSubviews", content);
}
