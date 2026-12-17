// SPDX-License-Identifier: GPL-3.0-or-later
//
// Round 27 firmware cross-check for the iOS 18 HID event packer (kernel/hid_format.h): feeds
// the bytes the new packer actually produces into the iOS 18 firmware's own queue parser
// (IOHIDEventCreateWithBytes, the one IOHIDEventSystemClientQueueCallback calls), checks what
// it parsed, and checks the 2x2 layout matrix (header layout x digitizer layout) to confirm
// both differences found in round 26.  Build:
//   xcrun -sdk iphoneos clang++ -std=c++17 -arch arm64e -miphoneos-version-min=27.0 -O1 -g \
//     -I. -framework Foundation -framework IOKit tests/guest/hidpack18.cpp -o build/guest/hidpack18
#include <CoreFoundation/CoreFoundation.h>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cmath>

#include "kernel/hid_format.h"

using namespace hidfmt;

extern "C" {
typedef struct __IOHIDEvent* IOHIDEventRef;
IOHIDEventRef IOHIDEventCreateDigitizerEvent(CFAllocatorRef, uint64_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t,
                                             double, double, double, double, double, Boolean, Boolean, uint32_t);
IOHIDEventRef IOHIDEventCreateDigitizerFingerEvent(CFAllocatorRef, uint64_t, uint32_t, uint32_t, uint32_t, double,
                                                   double, double, double, double, Boolean, Boolean, uint32_t);
void IOHIDEventAppendEvent(IOHIDEventRef, IOHIDEventRef, uint32_t);
void IOHIDEventSetIntegerValue(IOHIDEventRef, uint32_t, CFIndex);
void IOHIDEventSetSenderID(IOHIDEventRef, uint64_t);
CFDataRef IOHIDEventCreateData(CFAllocatorRef, IOHIDEventRef);
IOHIDEventRef IOHIDEventCreateWithBytes(CFAllocatorRef, const uint8_t*, CFIndex);
CFArrayRef IOHIDEventGetChildren(IOHIDEventRef);
CFIndex IOHIDEventGetIntegerValue(IOHIDEventRef, uint32_t);
double IOHIDEventGetFloatValue(IOHIDEventRef, uint32_t);
uint32_t IOHIDEventGetType(IOHIDEventRef);
const uint8_t* IOHIDEventGetDataValue(IOHIDEventRef, uint32_t);
}

static int pass, fail;
static void check(const char* what, bool ok, const char* detail = "") {
  if (ok) { ++pass; std::printf("PASS %s%s%s\n", what, *detail ? " :: " : "", detail); }
  else { ++fail; std::printf("FAIL %s%s%s\n", what, *detail ? " :: " : "", detail); }
}

struct Parsed {
  IOHIDEventRef e = nullptr;
  CFArrayRef kids = nullptr;
  long children = -1;
};

static Parsed parse(const uint8_t* b, size_t n) {
  Parsed p;
  p.e = IOHIDEventCreateWithBytes(nullptr, b, static_cast<CFIndex>(n));
  if (p.e) {
    p.kids = IOHIDEventGetChildren(p.e);
    p.children = p.kids ? static_cast<long>(CFArrayGetCount(p.kids)) : -1;
  }
  return p;
}

// Parse an entry of the packer, check parent fields and that the firmware's own serializer
// re-emits exactly the bytes the packer wrote (every field understood and canonical).
static void check_entry(const char* tag, const uint8_t* b, size_t n, uint32_t want_children, double wx, double wy,
                        int want_mask, int want_range, int want_touch) {
  char d[320];
  Parsed p = parse(b, n);
  std::snprintf(d, sizeof d, "len %zu, %s, type %u, children %ld (want %u)", n, p.e ? "event" : "NULL",
                p.e ? IOHIDEventGetType(p.e) : 0u, p.children, want_children);
  bool ok = p.e && IOHIDEventGetType(p.e) == 11 && p.children == static_cast<long>(want_children);
  check(tag, ok, d);
  if (!p.e) return;
  double x = IOHIDEventGetFloatValue(p.e, 0xB0000), y = IOHIDEventGetFloatValue(p.e, 0xB0001);
  long mask = static_cast<long>(IOHIDEventGetIntegerValue(p.e, 0xB0007));
  long range = static_cast<long>(IOHIDEventGetIntegerValue(p.e, 0xB0008));
  long touch = static_cast<long>(IOHIDEventGetIntegerValue(p.e, 0xB0009));
  std::snprintf(d, sizeof d, "x %.5f y %.5f (want %.5f,%.5f), mask %#lx (want %#x), range %ld touch %ld",
                x, y, wx, wy, mask, want_mask, range, touch);
  check(tag, std::fabs(x - wx) < 1e-4 && std::fabs(y - wy) < 1e-4 && mask == want_mask && range == want_range &&
                 touch == want_touch, d);
  CFDataRef re = IOHIDEventCreateData(nullptr, p.e);
  const uint8_t* rb = CFDataGetBytePtr(re);
  long rn = CFDataGetLength(re);
  if (rn == static_cast<long>(n) && std::memcmp(rb, b, n) == 0) {
    ++pass; std::printf("PASS %s: firmware reserializes the packed bytes identically\n", tag);
  } else {
    long diff = -1;
    if (rn == static_cast<long>(n)) for (size_t i = 0; i < n; ++i) if (rb[i] != b[i]) { diff = static_cast<long>(i); break; }
    std::snprintf(d, sizeof d, "packed %zu, reserialized %ld, first diff %ld", n, rn, diff);
    check(tag, false, d);
  }
  CFRelease(re);
  CFRelease(p.e);
}

// ---- the 2x2 matrix: header layout (flat / per-event) x digitizer data (104 fixed / 160 double) ----
static size_t build_variant(int flat, int d104, uint8_t* out, size_t cap) {
  // hand + finger at (0.5, 0.6), range/touch, integrated hand, same values iDroid sends.
  const uint64_t ts = 0x1111111111111111ull, sender = 0x10000025Eull;
  EventHeader h{};
  h.timestamp = ts; h.sender = sender; h.options = 0x30001; h.attribute_length = 0; h.event_count = 2;
  // iOS 18 data
  Digitizer18 h18{};
  h18.size = 104; h18.type = 11; h18.options = 0xB0001; h18.depth = 0;
  h18.x = fixed16(0.5, 0, 1); h18.y = fixed16(0.6, 0, 1);
  h18.transducer_type = 3; h18.event_mask = 3; h18.child_event_mask = 3;
  Digitizer18 f18{};
  f18.size = 104; f18.type = 11; f18.options = 0x30001; f18.depth = 1;
  f18.x = fixed16(0.5, 0, 1); f18.y = fixed16(0.6, 0, 1);
  f18.transducer_index = 1; f18.transducer_type = 2; f18.identity = 2; f18.event_mask = 3;
  f18.orientation_type = 2; f18.quality = f18.density = f18.irregularity = fixed16(1.0, 0, 32767);
  f18.major_radius = f18.minor_radius = fixed16(5.0, 0, 32767);
  // iOS 27 data (160, doubles)
  Digitizer27 h27{};
  h27.size = 160; h27.type = 11; h27.options = 0xB0001; h27.x = 0.5; h27.y = 0.6; h27.transducer_type = 3;
  h27.event_mask = 3; h27.child_event_mask = 3;
  Digitizer27 f27{};
  f27.size = 160; f27.type = 11; f27.options = 0x30001; f27.depth = 1; f27.x = 0.5; f27.y = 0.6;
  f27.transducer_index = 1; f27.transducer_type = 2; f27.identity = 2; f27.event_mask = 3; f27.orientation_type = 2;
  f27.quality = f27.density = f27.irregularity = 1.0; f27.major_radius = f27.minor_radius = 5.0;
  size_t off = 0;
  if (flat) {
    std::memcpy(out, &h, 28); off = 28;
    if (d104) { std::memcpy(out + off, &h18, 104); off += 104; std::memcpy(out + off, &f18, 104); off += 104; }
    else { std::memcpy(out + off, &h27, 160); off += 160; std::memcpy(out + off, &f27, 160); off += 160; }
  } else {
    std::memcpy(out, &h, 28); off = 28;
    EventHeader fh = h; fh.options = 0x30001;
    if (d104) {
      std::memcpy(out + off, &h18, 104); off += 104;
      std::memcpy(out + off, &fh, 28); off += 28;
      std::memcpy(out + off, &f18, 104); off += 104;
    } else {
      std::memcpy(out + off, &h27, 160); off += 160;
      std::memcpy(out + off, &fh, 28); off += 28;
      std::memcpy(out + off, &f27, 160); off += 160;
    }
  }
  (void)cap;
  return off;
}

int main() {
  std::printf("hidpack18: firmware parser cross-check (iOS 18.6.2)\n");
  // ---- Task D: 2x2 matrix, same input values, one variable at a time ----
  struct { const char* name; int flat, d104; } cases[] = {
    {"A: flat header + 104 fixed", 1, 1},
    {"B: flat header + 160 doubles", 1, 0},
    {"C: per-event headers + 104 fixed", 0, 1},
    {"D: per-event headers + 160 doubles", 0, 0},
  };
  for (auto& c : cases) {
    uint8_t b[1024];
    size_t n = build_variant(c.flat, c.d104, b, sizeof b);
    Parsed p = parse(b, n);
    char d[256];
    double x = p.e ? IOHIDEventGetFloatValue(p.e, 0xB0000) : -1, y = p.e ? IOHIDEventGetFloatValue(p.e, 0xB0001) : -1;
    long mask = p.e ? static_cast<long>(IOHIDEventGetIntegerValue(p.e, 0xB0007)) : -1;
    std::snprintf(d, sizeof d, "len %zu -> %s, type %u, children %ld, x %.3f y %.3f, mask %#lx", n,
                  p.e ? "event" : "NULL", p.e ? IOHIDEventGetType(p.e) : 0u, p.children, x, y, mask);
    // A is the format the packer emits and must parse completely; B/C/D are the other
    // combinations, expected not to yield a correct event (report what they actually do).
    if (c.flat && c.d104) check("matrix A (flat+104) parses correctly", p.e && IOHIDEventGetType(p.e) == 11 && p.children == 1 && std::fabs(x - 0.5) < 1e-3 && std::fabs(y - 0.6) < 1e-3 && mask == 3, d);
    else std::printf("INFO matrix %s: %s\n", c.name, d);
    if (p.e) CFRelease(p.e);
  }

  // ---- actual packer bytes over the touch lifecycle -> firmware parser ----
  {
    TouchFinger st[5]{};
    uint8_t b[2048];
    const float rim = 0.02f;
    // 1. single tap: down (0.3, 0.7), move (0.31, 0.7), up
    check("state down", touch_state_update(st, 0, 0, 0.3f, 0.7f, rim, rim));
    size_t n = touch_entry18(st, 0, 0, 0x1111, 0x2222, b, sizeof b);
    check("packer single down = 236 B", n == 236, "");
    check_entry("down", b, n, 1, 0.3, 0.7, 3, 1, 1);
    check("state move", touch_state_update(st, 0, 1, 0.31f, 0.7f, rim, rim));
    n = touch_entry18(st, 0, 1, 0x2222, 0x2222, b, sizeof b);
    check_entry("move", b, n, 1, 0.31, 0.7, 4, 1, 1);
    check("state up", touch_state_update(st, 0, 2, 0.31f, 0.7f, rim, rim));
    n = touch_entry18(st, 0, 2, 0x3333, 0x2222, b, sizeof b);
    check_entry("up", b, n, 1, 0.31, 0.7, 3, 0, 0);

    // 2. two-finger gesture: down f0, down f1, move f0, lift f1 (early), lift f0
    TouchFinger t2[5]{};
    check("2f f0 down", touch_state_update(t2, 0, 0, 0.2f, 0.3f, rim, rim));
    n = touch_entry18(t2, 0, 0, 1, 9, b, sizeof b);
    check("packer 2f first down = 236 B", n == 236, "");
    check_entry("2f f0 down", b, n, 1, 0.2, 0.3, 3, 1, 1);
    check("2f f1 down", touch_state_update(t2, 1, 0, 0.8f, 0.7f, rim, rim));
    n = touch_entry18(t2, 1, 0, 2, 9, b, sizeof b);
    check("packer 2f second down = 340 B", n == 340, "");
    check_entry("2f f1 down", b, n, 2, 0.8, 0.7, 3, 1, 1);
    check("2f f0 move", touch_state_update(t2, 0, 1, 0.21f, 0.31f, rim, rim));
    n = touch_entry18(t2, 0, 1, 3, 9, b, sizeof b);
    check_entry("2f f0 move", b, n, 2, 0.21, 0.31, 4, 1, 1);
    check("2f f1 lift early", touch_state_update(t2, 1, 2, 0.8f, 0.7f, rim, rim));
    n = touch_entry18(t2, 1, 2, 4, 9, b, sizeof b);
    check("packer 2f early lift = 340 B", n == 340, "");
    check_entry("2f f1 lift", b, n, 2, 0.8, 0.7, 3, 1, 1);
    check("2f f0 lift", touch_state_update(t2, 0, 2, 0.21f, 0.31f, rim, rim));
    n = touch_entry18(t2, 0, 2, 5, 9, b, sizeof b);
    check_entry("2f f0 lift", b, n, 1, 0.21, 0.31, 3, 0, 0);
    bool stuck = false;
    for (int k = 0; k < 5; ++k) if (t2[k].down) stuck = true;
    check("no stuck contact after two-finger gesture", !stuck);

    // 3. cancel
    TouchFinger c[5]{};
    touch_state_update(c, 2, 0, 0.4f, 0.4f, rim, rim);
    n = touch_entry18(c, 2, 0, 6, 9, b, sizeof b);
    check_entry("cancel: down", b, n, 1, 0.4, 0.4, 3, 1, 1);
    touch_state_update(c, 2, 3, 0.4f, 0.4f, rim, rim);
    n = touch_entry18(c, 2, 3, 7, 9, b, sizeof b);
    check_entry("cancel: cancel", b, n, 1, 0.4, 0.4, 0x83, 0, 0);

    // 4. edge swipe: down at the bottom rim (y = 0.99), keep the flag on move/up
    TouchFinger e[5]{};
    touch_state_update(e, 0, 0, 0.5f, 0.99f, rim, rim);
    n = touch_entry18(e, 0, 0, 8, 9, b, sizeof b);
    check_entry("edge: down (finger mask 0x803)", b, n, 1, 0.5, 0.99, 3, 1, 1);
    {
      Parsed p = parse(b, n);
      bool ok = p.e && p.children == 1;
      if (ok) {
        IOHIDEventRef child = (IOHIDEventRef)CFArrayGetValueAtIndex(p.kids, 0);
        long cm = static_cast<long>(IOHIDEventGetIntegerValue(child, 0xB0007));
        std::printf("INFO edge down child mask = %#lx (expect 0x803 = range|touch|from-edge-tip)\n", cm);
        ok = cm == 0x803;
      }
      check("edge down: finger mask carries kFromEdgeTip in firmware's parsed child", ok);
      if (p.e) CFRelease(p.e);
    }
    touch_state_update(e, 0, 1, 0.5f, 0.6f, rim, rim);
    n = touch_entry18(e, 0, 1, 9, 9, b, sizeof b);
    check_entry("edge: move", b, n, 1, 0.5, 0.6, 4, 1, 1);
    touch_state_update(e, 0, 2, 0.5f, 0.6f, rim, rim);
    n = touch_entry18(e, 0, 2, 10, 9, b, sizeof b);
    check_entry("edge: up", b, n, 1, 0.5, 0.6, 3, 0, 0);

    // 5. two independent taps with the finger id reused
    TouchFinger tp[5]{};
    touch_state_update(tp, 0, 0, 0.25f, 0.75f, rim, rim);
    n = touch_entry18(tp, 0, 0, 11, 9, b, sizeof b);
    check_entry("tap1 down", b, n, 1, 0.25, 0.75, 3, 1, 1);
    touch_state_update(tp, 0, 2, 0.25f, 0.75f, rim, rim);
    n = touch_entry18(tp, 0, 2, 12, 9, b, sizeof b);
    check_entry("tap1 up", b, n, 1, 0.25, 0.75, 3, 0, 0);
    touch_state_update(tp, 0, 0, 0.6f, 0.2f, rim, rim);
    n = touch_entry18(tp, 0, 0, 13, 9, b, sizeof b);
    check_entry("tap2 down (same finger slot)", b, n, 1, 0.6, 0.2, 3, 1, 1);
    touch_state_update(tp, 0, 2, 0.6f, 0.2f, rim, rim);
    n = touch_entry18(tp, 0, 2, 14, 9, b, sizeof b);
    check_entry("tap2 up", b, n, 1, 0.6, 0.2, 3, 0, 0);
  }

  // ---- our packed down entry vs the firmware's own serializer for the same event ----
  {
    const uint64_t ts = 0x1111111111111111ull, sender = 0x10000025Eull;
    IOHIDEventRef h = IOHIDEventCreateDigitizerEvent(nullptr, ts, 3, 0, 0, 3, 0, 0.3, 0.7, 0, 0, 0, 1, 1, 0);
    IOHIDEventRef f = IOHIDEventCreateDigitizerFingerEvent(nullptr, ts, 1, 2, 3, 0.3, 0.7, 0, 0, 0, 1, 1, 0);
    IOHIDEventAppendEvent(h, f, 0);
    IOHIDEventSetIntegerValue(h, 0xB0019, 1);  // kIOHIDEventFieldDigitizerIsDisplayIntegrated
    IOHIDEventSetSenderID(h, sender);
    CFDataRef d = IOHIDEventCreateData(nullptr, h);
    const uint8_t* fb = CFDataGetBytePtr(d);
    long fn = CFDataGetLength(d);
    TouchFinger st[5]{};
    touch_state_update(st, 0, 0, 0.3f, 0.7f, 0.02f, 0.02f);
    uint8_t pb[256];
    size_t pn = touch_entry18(st, 0, 0, ts, sender, pb, sizeof pb);
    bool same = pn == static_cast<size_t>(fn) && std::memcmp(pb, fb, pn) == 0;
    char det[160];
    std::snprintf(det, sizeof det, "packer %zu B, firmware serializer %ld B%s", pn, fn, same ? "" : " (bytes differ)");
    if (!same) {
      for (size_t i = 0; i < pn && i < static_cast<size_t>(fn); ++i)
        if (pb[i] != fb[i]) { std::printf("INFO first diff at %zu: packer %02x, firmware %02x\n", i, pb[i], fb[i]); break; }
    }
    check("packed down entry is byte-identical to the firmware's own serializer (same event)", same, det);
    CFRelease(d);
    CFRelease(h);
  }

  // ---- orientation entry into the firmware parser ----
  {
    uint8_t b[160];
    size_t n = orientation_entry18(3, 0x123456789ull, 0x10000025Eull, b, sizeof b);
    check("packer orientation = 100 B", n == 100, "");
    Parsed p = parse(b, n);
    char d[256];
    IOHIDEventRef ch = p.kids && p.children ? (IOHIDEventRef)CFArrayGetValueAtIndex(p.kids, 0) : nullptr;
    const uint8_t* td = ch && IOHIDEventGetIntegerValue(ch, 0x10003) == 8 ? IOHIDEventGetDataValue(ch, 0x10004) : nullptr;
    uint64_t t = 0; if (td) std::memcpy(&t, td, 8);
    std::snprintf(d, sizeof d, "type %u usage %ld children %ld child page %lx usage %ld len %ld time %llx",
                  p.e ? IOHIDEventGetType(p.e) : 0u, p.e ? (long)IOHIDEventGetIntegerValue(p.e, 0xA0004) : -1,
                  p.children, ch ? (long)IOHIDEventGetIntegerValue(ch, 0x10000) : -1,
                  ch ? (long)IOHIDEventGetIntegerValue(ch, 0x10001) : -1, ch ? (long)IOHIDEventGetIntegerValue(ch, 0x10003) : -1,
                  (unsigned long long)t);
    check("orientation parses (type 10, usage 103, vendor child with time)", p.e && IOHIDEventGetType(p.e) == 10 &&
              p.children == 1 && IOHIDEventGetIntegerValue(p.e, 0xA0004) == 103 && ch && IOHIDEventGetIntegerValue(ch, 0x10000) == 0xFF15 &&
              IOHIDEventGetIntegerValue(ch, 0x10001) == 2 && t == 0x123456789ull, d);
    if (p.e) {
      CFDataRef re = IOHIDEventCreateData(nullptr, p.e);
      const uint8_t* rb = CFDataGetBytePtr(re);
      bool same = CFDataGetLength(re) == static_cast<long>(n) && std::memcmp(rb, b, n) == 0;
      check("orientation: firmware reserializes the packed bytes identically", same);
      CFRelease(re);
      CFRelease(p.e);
    }
  }

  std::printf("hidpack18: %d passed, %d failed\n", pass, fail);
  return fail ? 1 : 0;
}
