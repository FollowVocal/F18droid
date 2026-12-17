// SPDX-License-Identifier: GPL-3.0-or-later
//
// Host tests for kernel/hid_format.h: the iOS 18 HID event packer (flat entry, 104-byte
// 16.16 digitizer data) over the full touch lifecycle, and the iOS 27 packer against a copy
// of the serialization the pre-round-27 kernel (357) emitted, byte for byte.
// Build (ASan/UBSan):
//   clang++ -std=c++17 -Wall -Wextra -Werror -fsanitize=address,undefined -I. \
//     tests/host/hidpacktest.cpp -o build/host/hidpacktest
#include "kernel/hid_format.h"

#include <cstdint>
#include <cstdio>
#include <cstring>

using namespace hidfmt;

static int failures;
#define CHECK(cond, ...) do { if (!(cond)) { ++failures; std::printf("FAIL: " __VA_ARGS__); std::printf("\n"); } } while (0)

// ---- reference: the serialization of the pre-round-27 kernel/iokit.cpp (357) ----
// Copied from that file's touch_from_host / orientation_from_host; it is the oracle for the
// "iOS 27 output is byte-identical to 357" requirement.
namespace ref {
struct Finger { bool down, from_edge; float x, y; };
struct Header {
  uint64_t timestamp, sender;
  uint32_t options, attribute_length, event_count;
} __attribute__((packed));
struct Digitizer {
  uint32_t size, type, options;
  uint8_t depth, reserved[3];
  double x, y, z;
  uint32_t transducer_index, transducer_type, identity, event_mask, child_event_mask, button_mask;
  double tip_pressure, barrel_pressure, twist;
  uint32_t orientation_type, pad;
  double quality, density, irregularity, major_radius, minor_radius, accuracy;
  uint32_t generation, will_update_mask, did_update_mask, pad2;
} __attribute__((packed));
static_assert(sizeof(Digitizer) == 160);

// The old touch_from_host serialization, as 357 had it: validate the transition, update the
// state (clamp, down, from_edge), then emit per-event headers with 160-byte double data.
static size_t touch27(Finger st[5], uint32_t finger, uint32_t phase, float x, float y, float rim_x, float rim_y,
                      uint64_t ts, uint64_t sender, uint8_t* out) {
  if (finger >= 5 || phase > 3) return 0;
  auto& f = st[finger];
  if ((phase == 0) == f.down) return 0;
  f.x = x < 0 ? 0 : x > 1 ? 1 : x;
  f.y = y < 0 ? 0 : y > 1 ? 1 : y;
  f.down = phase < 2;
  enum : uint32_t { kRange = 1, kTouch = 2, kPosition = 4, kCancel = 1u << 7, kFromEdgeTip = 1u << 11 };
  constexpr uint32_t kOptRange = 1u << 16, kOptTouch = 1u << 17, kOptDisplayIntegrated = 1u << 19;
  constexpr uint32_t kDigitizer = 11, kHand = 3, kFinger = 2;
  uint32_t change = phase == 1 ? kPosition : (kRange | kTouch);
  if (phase == 0) f.from_edge = f.x < rim_x || f.x > 1 - rim_x || f.y < rim_y || f.y > 1 - rim_y;
  if (phase == 3) change |= kCancel;
  if (f.from_edge) change |= kFromEdgeTip;
  struct Element { Header h; Digitizer e; } __attribute__((packed));
  Element q[6] = {};
  Header head{};
  head.timestamp = ts;
  head.sender = sender;
  Digitizer hand{};
  hand.size = sizeof hand;
  hand.type = kDigitizer;
  hand.transducer_type = kHand;
  hand.event_mask = change & ~kFromEdgeTip;
  unsigned active = 0;
  uint32_t n = 1;
  for (uint32_t k = 0; k < 5; ++k) {
    auto& g = st[k];
    bool changed = k == finger;
    if (!g.down && !changed) continue;
    if (g.down) ++active;
    Digitizer e{};
    e.size = sizeof e;
    e.type = kDigitizer;
    e.options = 1 | (g.down ? kOptRange | kOptTouch : 0);
    e.depth = 1;
    e.x = g.x;
    e.y = g.y;
    e.transducer_index = k + 1;
    e.transducer_type = kFinger;
    e.identity = k + 2;
    e.event_mask = changed ? change : 0;
    e.orientation_type = 2;
    e.quality = e.density = e.irregularity = 1.0;
    e.major_radius = e.minor_radius = 5.0;
    hand.child_event_mask |= e.event_mask;
    q[n].h = head;
    q[n].h.options = e.options;
    q[n++].e = e;
  }
  head.options = 1 | (active ? kOptRange | kOptTouch : 0);
  hand.options = head.options | kOptDisplayIntegrated;
  hand.x = f.x;
  hand.y = f.y;
  q[0].h = head;
  q[0].e = hand;
  for (uint32_t k = 0; k < n; ++k) q[k].h.event_count = n;
  const size_t size = n * sizeof(Element);
  std::memcpy(out, q, size);
  return size;
}

static size_t orientation27(uint32_t orientation, uint64_t ts, uint64_t sender, uint8_t* out) {
  if (orientation < 1 || orientation > 6) return 0;
  struct {
    Header h;
    uint32_t size, type, options;
    uint8_t depth, reserved[3];
    uint32_t usage, unused[3], orientation_type;
    Header child_h;
    uint32_t csize, ctype, coptions;
    uint8_t cdepth, creserved[3];
    uint16_t vpage, vusage;
    uint32_t version, length;
    uint64_t time;
  } __attribute__((packed)) q{};
  q.h.timestamp = ts;
  q.h.sender = sender;
  q.h.event_count = 2;
  q.size = 36;
  q.type = 10;
  q.usage = 100 + orientation;
  q.orientation_type = 1;
  q.child_h = q.h;
  q.child_h.event_count = 1;
  q.csize = 36;
  q.ctype = 1;
  q.cdepth = 1;
  q.vpage = 0xFF15;
  q.vusage = 2;
  q.length = sizeof q.time;
  q.time = q.h.timestamp;
  static_assert(sizeof q == 128);
  std::memcpy(out, &q, sizeof q);
  return sizeof q;
}
}  // namespace ref

struct Recorder {
  TouchFinger st[5]{};
  uint32_t finger = 0;
  int bad = 0;
  static constexpr float kRimX = 0.02f, kRimY = 0.02f;
  bool step(uint32_t f, uint32_t phase, float x, float y) {
    return touch_state_update(st, f, phase, x, y, kRimX, kRimY);
  }
  size_t entry(uint8_t* out, size_t cap, uint64_t ts = 0x1000, uint64_t sender = 0x10000025Eull) {
    return touch_entry18(st, finger, finger_phase, ts, sender, out, cap);
  }
  uint32_t finger_phase = 0;
  size_t last(uint8_t* out, size_t cap, uint64_t ts = 0x1000, uint64_t sender = 0x10000025Eull) {
    return finger >= 5 ? 0 : touch_entry18(st, finger, finger_phase, ts, sender, out, cap);
  }
  size_t do_step(uint32_t f, uint32_t phase, float x, float y, uint8_t* out, size_t cap, uint64_t ts = 0x1000) {
    finger = f; finger_phase = phase;
    if (!step(f, phase, x, y)) return 0;
    return last(out, cap, ts);
  }
};

// Header/data accessors for the iOS 18 entry.
static const EventHeader& H(const uint8_t* b) { return *reinterpret_cast<const EventHeader*>(b); }
static const Digitizer18& D(const uint8_t* b, uint32_t i) {
  return *reinterpret_cast<const Digitizer18*>(b + kHeaderSize + i * kDigitizerSize18);
}

int main() {
  uint8_t buf[2048];

  // ---------- 1. single-finger lifecycle on iOS 18 ----------
  {
    Recorder r;
    // down at (0.25, 0.6), no rim
    size_t n = r.do_step(0, 0, 0.25f, 0.6f, buf, sizeof buf);
    CHECK(n == 236, "single down: entry %zu (want 236)", n);
    if (n == 236) {
      CHECK(H(buf).event_count == 2 && H(buf).options == 0x30001 && H(buf).attribute_length == 0, "down header");
      CHECK(H(buf).timestamp == 0x1000 && H(buf).sender == 0x10000025Eull, "down ts/sender");
      const Digitizer18& h = D(buf, 0);
      const Digitizer18& f = D(buf, 1);
      CHECK(h.size == 104 && h.type == 11 && h.options == 0xB0001 && h.depth == 0, "down hand hdr");
      CHECK(h.x == 0x4000 && h.y == 0x9999 && h.z == 0, "down hand x/y fixed (%d,%d)", h.x, h.y);
      CHECK(h.transducer_index == 0 && h.transducer_type == 3 && h.identity == 0, "down hand ids");
      CHECK(h.event_mask == 3 && h.child_event_mask == 3, "down hand masks %#x/%#x", h.event_mask, h.child_event_mask);
      CHECK(h.button_mask == 0 && h.tip_pressure == 0 && h.orientation_type == 0, "down hand zero fields");
      CHECK(h.quality == 0 && h.density == 0 && h.irregularity == 0 && h.major_radius == 0 && h.minor_radius == 0, "hand q/r zero");
      CHECK(h.generation == 0 && h.will_update_mask == 0 && h.did_update_mask == 0, "hand gen/will/did zero");
      CHECK(f.size == 104 && f.type == 11 && f.options == 0x30001 && f.depth == 1, "down finger hdr");
      CHECK(f.x == 0x4000 && f.y == 0x9999, "down finger x/y");
      CHECK(f.transducer_index == 1 && f.transducer_type == 2 && f.identity == 2, "down finger ids");
      CHECK(f.event_mask == 3 && f.child_event_mask == 0, "down finger mask");
      CHECK(f.orientation_type == 2, "down finger orientation_type");
      CHECK(f.quality == 0x10000 && f.density == 0x10000 && f.irregularity == 0x10000, "down finger quality");
      CHECK(f.major_radius == 0x50000 && f.minor_radius == 0x50000 && f.accuracy == 0, "down finger radius");
      CHECK(f.button_mask == 0 && f.tip_pressure == 0 && f.field56 == 0 && f.field60 == 0, "down finger zeros");
    }
    // move to (0.7, 0.3)
    n = r.do_step(0, 1, 0.7f, 0.3f, buf, sizeof buf, 0x2000);
    CHECK(n == 236, "move: entry %zu", n);
    if (n == 236) {
      const Digitizer18& h = D(buf, 0);
      const Digitizer18& f = D(buf, 1);
      CHECK(H(buf).event_count == 2 && H(buf).options == 0x30001, "move header");
      CHECK(h.event_mask == 4 && h.child_event_mask == 4 && f.event_mask == 4, "move masks %#x/%#x/%#x", h.event_mask, h.child_event_mask, f.event_mask);
      CHECK(f.x == 0xB333 && f.y == 0x4CCC, "move finger x/y (%#x,%#x)", f.x, f.y);
      CHECK(h.x == 0xB333 && h.y == 0x4CCC, "move hand follows changed finger");
      CHECK(h.options == 0xB0001 && f.options == 0x30001, "move options");
    }
    // up at (0.7, 0.3)
    n = r.do_step(0, 2, 0.7f, 0.3f, buf, sizeof buf, 0x3000);
    CHECK(n == 236, "up: entry %zu", n);
    if (n == 236) {
      const Digitizer18& h = D(buf, 0);
      const Digitizer18& f = D(buf, 1);
      CHECK(H(buf).event_count == 2 && H(buf).options == 1, "up header options %#x", H(buf).options);
      CHECK(h.options == 0x80001 && f.options == 1, "up data options %#x/%#x", h.options, f.options);
      CHECK(h.event_mask == 3 && h.child_event_mask == 3 && f.event_mask == 3, "up masks");
      CHECK(!r.st[0].down, "up clears state");
    }
    // another up with no contact is ignored
    CHECK(!r.step(0, 2, 0.5f, 0.5f), "second up ignored");
    CHECK(r.do_step(0, 1, 0.5f, 0.5f, buf, sizeof buf) == 0, "move without contact ignored");
  }

  // ---------- 2. cancel, edge, finger slots, two-finger, two taps, id reuse ----------
  {
    Recorder r;
    // cancel: down then cancel
    r.do_step(0, 0, 0.4f, 0.4f, buf, sizeof buf);
    size_t n = r.do_step(0, 3, 0.4f, 0.4f, buf, sizeof buf, 0x500);
    CHECK(n == 236, "cancel entry %zu", n);
    if (n == 236) {
      const Digitizer18& h = D(buf, 0);
      const Digitizer18& f = D(buf, 1);
      CHECK(h.event_mask == 0x83 && f.event_mask == 0x83 && h.child_event_mask == 0x83, "cancel masks %#x/%#x", h.event_mask, f.event_mask);
      CHECK(H(buf).options == 1 && h.options == 0x80001 && f.options == 1, "cancel options");
      CHECK(!r.st[0].down, "cancel clears state");
    }
    // edge down from the bottom rim (y >= 1 - rim_y): from_edge on down and kept to the lift
    Recorder e;
    n = e.do_step(2, 0, 0.5f, 0.99f, buf, sizeof buf);
    CHECK(e.st[2].from_edge, "edge flag set on down at rim");
    CHECK(n == 236, "edge down entry %zu", n);
    if (n == 236) {
      const Digitizer18& h = D(buf, 0);
      const Digitizer18& f = D(buf, 1);
      CHECK(h.event_mask == 3 && f.event_mask == 0x803, "edge down masks %#x/%#x", h.event_mask, f.event_mask);
      CHECK(h.child_event_mask == 0x803, "edge child mask %#x", h.child_event_mask);
      CHECK(f.transducer_index == 3 && f.identity == 4, "edge finger slot 2 ids");
    }
    n = e.do_step(2, 1, 0.5f, 0.6f, buf, sizeof buf);
    if (n == 236) {
      const Digitizer18& h = D(buf, 0);
      const Digitizer18& f = D(buf, 1);
      CHECK(h.event_mask == 4 && f.event_mask == 0x804 && h.child_event_mask == 0x804, "edge move masks %#x/%#x/%#x", h.event_mask, f.event_mask, h.child_event_mask);
    }
    n = e.do_step(2, 2, 0.5f, 0.6f, buf, sizeof buf);
    if (n == 236) {
      const Digitizer18& f = D(buf, 1);
      CHECK(f.event_mask == 0x803 && D(buf, 0).event_mask == 3, "edge up masks %#x/%#x", D(buf, 0).event_mask, f.event_mask);
    }
    CHECK(e.st[2].from_edge, "edge flag kept to lift");
    // two fingers
    Recorder t;
    n = t.do_step(0, 0, 0.3f, 0.3f, buf, sizeof buf);
    CHECK(n == 236, "2f first down %zu", n);
    n = t.do_step(1, 0, 0.7f, 0.7f, buf, sizeof buf, 0x1100);
    CHECK(n == 340, "2f second down entry %zu (want 340)", n);
    if (n == 340) {
      CHECK(H(buf).event_count == 3, "2f down count %u", H(buf).event_count);
      CHECK(H(buf).options == 0x30001, "2f down header options");
      const Digitizer18& h = D(buf, 0);
      const Digitizer18& f0 = D(buf, 1);
      const Digitizer18& f1 = D(buf, 2);
      CHECK(f0.transducer_index == 1 && f0.identity == 2 && f0.event_mask == 0, "2f f0 unchanged");
      CHECK(f1.transducer_index == 2 && f1.identity == 3 && f1.event_mask == 3, "2f f1 changed");
      CHECK(h.event_mask == 3 && h.child_event_mask == 3, "2f hand masks %#x/%#x", h.event_mask, h.child_event_mask);
      CHECK(f0.options == 0x30001 && f1.options == 0x30001, "2f finger options");
    }
    // move finger 0 only: f1 stays, mask 0
    n = t.do_step(0, 1, 0.32f, 0.32f, buf, sizeof buf, 0x1200);
    CHECK(n == 340, "2f move entry %zu", n);
    if (n == 340) {
      const Digitizer18& f0 = D(buf, 1);
      const Digitizer18& f1 = D(buf, 2);
      CHECK(f0.event_mask == 4 && f1.event_mask == 0 && D(buf, 0).child_event_mask == 4, "2f move masks %#x/%#x", f0.event_mask, f1.event_mask);
      CHECK(f0.x == 0x51EB && f1.x == 0xB333, "2f move coords");
    }
    // finger 1 lifts early: f0 down, f1 up
    n = t.do_step(1, 2, 0.7f, 0.7f, buf, sizeof buf, 0x1300);
    CHECK(n == 340, "2f early lift entry %zu", n);
    if (n == 340) {
      CHECK(H(buf).event_count == 3 && H(buf).options == 0x30001, "2f early lift hdr %u/%#x", H(buf).event_count, H(buf).options);
      const Digitizer18& f0 = D(buf, 1);
      const Digitizer18& f1 = D(buf, 2);
      CHECK(f0.options == 0x30001 && f0.event_mask == 0, "2f early lift f0 stays");
      CHECK(f1.options == 1 && f1.event_mask == 3, "2f early lift f1 up");
      CHECK(D(buf, 0).event_mask == 3 && D(buf, 0).options == 0xB0001, "2f early lift hand");
      CHECK(!t.st[0].down == false && t.st[0].down && !t.st[1].down, "2f early lift state");
    }
    // last finger lifts
    n = t.do_step(0, 2, 0.32f, 0.32f, buf, sizeof buf, 0x1400);
    CHECK(n == 236, "final lift entry %zu (want 236)", n);
    if (n == 236) {
      CHECK(H(buf).options == 1 && H(buf).event_count == 2, "final lift hdr %#x/%u", H(buf).options, H(buf).event_count);
      CHECK(D(buf, 0).options == 0x80001 && D(buf, 1).options == 1 && D(buf, 1).event_mask == 3, "final lift data");
    }
    for (int k = 0; k < 5; ++k) CHECK(!t.st[k].down, "no stuck contact after all lifts (slot %d)", k);
    // two independent taps, finger id reused: down/up, down/up on the same slot
    Recorder taps;
    CHECK(taps.do_step(0, 0, 0.2f, 0.8f, buf, sizeof buf) == 236, "tap1 down");
    CHECK(taps.do_step(0, 2, 0.2f, 0.8f, buf, sizeof buf) == 236, "tap1 up");
    CHECK(taps.do_step(0, 0, 0.6f, 0.2f, buf, sizeof buf) == 236, "tap2 down (reused id)");
    CHECK(taps.st[0].down && taps.st[0].x == 0.6f && taps.st[0].y == 0.2f, "tap2 state");
    CHECK(taps.do_step(0, 2, 0.6f, 0.2f, buf, sizeof buf) == 236, "tap2 up");
    // highest finger slot (4): index 5, identity 6
    Recorder hi;
    n = hi.do_step(4, 0, 0.9f, 0.1f, buf, sizeof buf);
    CHECK(n == 236 && D(buf, 1).transducer_index == 5 && D(buf, 1).identity == 6, "slot 4 ids %u/%u", D(buf, 1).transducer_index, D(buf, 1).identity);
  }

  // ---------- 3. state validation / invalid inputs ----------
  {
    Recorder r;
    CHECK(!r.step(5, 0, 0.5f, 0.5f), "finger 5 rejected");
    CHECK(!r.step(0, 4, 0.5f, 0.5f), "phase 4 rejected");
    CHECK(!r.step(0, 1, 0.5f, 0.5f), "move without contact rejected");
    CHECK(!r.step(0, 2, 0.5f, 0.5f), "up without contact rejected");
    CHECK(r.step(0, 0, 0.5f, 0.5f), "down accepted");
    CHECK(!r.step(0, 0, 0.5f, 0.5f), "second down rejected");
    CHECK(r.do_step(0, 1, 0.5f, 0.5f, buf, sizeof buf) == 236, "move after down accepted");
    // invalid builder arguments
    CHECK(touch_entry18(r.st, 0, 5, 1, 1, buf, sizeof buf) == 0, "entry phase 5 rejected");
    CHECK(touch_entry18(r.st, 5, 0, 1, 1, buf, sizeof buf) == 0, "entry finger 5 rejected");
  }

  // ---------- 4. capacity, bounds, uninitialized bytes ----------
  {
    Recorder r;
    r.do_step(0, 0, 0.2f, 0.2f, buf, sizeof buf);
    r.do_step(1, 0, 0.8f, 0.8f, buf, sizeof buf);
    // now two fingers down (from a fresh state, size 340)
    Recorder t;
    t.do_step(0, 0, 0.2f, 0.2f, buf, sizeof buf);
    t.do_step(1, 0, 0.8f, 0.8f, buf, sizeof buf);
    uint8_t out[hidfmt::kTouchEntryMax + 16];
    std::memset(out, 0xAA, sizeof out);
    // cap too small: no write at all
    size_t n = touch_entry18(t.st, 1, 0, 0x10, 0x20, out, 339);
    CHECK(n == 0, "cap 339 rejected: %zu", n);
    bool untouched = true;
    for (size_t i = 0; i < 400; ++i) if (out[i] != 0xAA) untouched = false;
    CHECK(untouched, "cap too small must not write");
    // exact capacity: 340 bytes written, nothing after
    n = touch_entry18(t.st, 1, 0, 0x10, 0x20, out, 340);
    CHECK(n == 340, "cap 340 accepted: %zu", n);
    bool tail_ok = true;
    for (size_t i = 340; i < sizeof out; ++i) if (out[i] != 0xAA) tail_ok = false;
    CHECK(tail_ok, "wrote past entry size");
    // maximum entry size (five fingers down, the fifth is the changed one)
    Recorder m;
    for (uint32_t k = 0; k < 5; ++k) {
      std::memset(buf, 0x55, sizeof buf);
      size_t sz = m.do_step(k, 0, 0.1f * (k + 1), 0.1f * (k + 1), buf, sizeof buf, 100 + k);
      CHECK(sz == 28 + 104 * static_cast<size_t>(2 + k), "five-finger slot %u entry %zu", k, sz);
    }
    uint8_t big[hidfmt::kTouchEntryMax];
    std::memset(big, 0xAA, sizeof big);
    n = touch_entry18(m.st, 4, 0, 0x99, 0x88, big, sizeof big);
    CHECK(n == hidfmt::kTouchEntryMax, "max entry %zu (want %zu)", n, hidfmt::kTouchEntryMax);
    CHECK(H(big).event_count == 6, "max entry count %u", H(big).event_count);
    // deterministic: same state & inputs produce the same bytes
    uint8_t a[hidfmt::kTouchEntryMax], b2[hidfmt::kTouchEntryMax];
    std::memset(a, 0, sizeof a); std::memset(b2, 0xFF, sizeof b2);
    size_t na = touch_entry18(m.st, 4, 0, 0x99, 0x88, a, sizeof a);
    size_t nb = touch_entry18(m.st, 4, 0, 0x99, 0x88, b2, sizeof b2);
    CHECK(na == nb && std::memcmp(a, b2, na) == 0, "deterministic bytes");
  }

  // ---------- 5. fixed 16.16 conversion: NaN/Inf/negative/out of range ----------
  {
    CHECK(fixed16(0.0, 0, 1) == 0, "0");
    CHECK(fixed16(0.25, 0, 1) == 0x4000, "0.25");
    CHECK(fixed16(0.6, 0, 1) == 0x9999, "0.6 truncates like the firmware");
    CHECK(fixed16(1.0, 0, 1) == 0x10000, "1.0");
    CHECK(fixed16(0.30000001, 0, 1) == 0x4CCC, "0.3");
    CHECK(fixed16(1.9, 0, 1) == 0x10000, "over 1 clamps");
    CHECK(fixed16(-0.4, 0, 1) == 0, "below 0 clamps");
    CHECK(fixed16(-0.5, -1, 1) == -0x8000, "negative fixed");
    CHECK(fixed16(5.0, 0, 32767) == 0x50000, "radius 5");
    CHECK(fixed16(1.0, 0, 32767) == 0x10000, "quality 1");
    CHECK(fixed16(1e30, 0, 32767) == 32767 * 65536, "huge clamps without overflow");
    CHECK(fixed16(-1e30, 0, 32767) == 0, "huge negative clamps to lo");
    double nan = 0.0 / 0.0, inf = 1.0 / 0.0;
    CHECK(fixed16(nan, 0, 1) == 0, "NaN -> 0");
    CHECK(fixed16(inf, 0, 1) == 0x10000, "+Inf clamps to hi");
    CHECK(fixed16(-inf, 0, 1) == 0, "-Inf clamps to lo");
    // NaN coordinates through a full down entry: fields are 0, no UB
    Recorder r;
    size_t n = r.do_step(0, 0, static_cast<float>(nan), static_cast<float>(inf), buf, sizeof buf);
    CHECK(n == 236, "NaN/Inf down entry %zu", n);
    if (n == 236) {
      CHECK(D(buf, 0).x == 0 && D(buf, 0).y == 0x10000, "NaN/Inf coords -> %d/%#x", D(buf, 0).x, D(buf, 0).y);
      CHECK(D(buf, 1).x == 0 && D(buf, 1).y == 0x10000, "finger NaN/Inf coords");
    }
  }

  // ---------- 6. orientation entry (iOS 18) ----------
  {
    uint8_t o[200];
    std::memset(o, 0xAA, sizeof o);
    size_t n = orientation_entry18(3, 0x777, 0x10000025Eull, o, sizeof o);
    CHECK(n == 100, "orientation18 entry %zu (want 100)", n);
    if (n == 100) {
      const EventHeader& h = *reinterpret_cast<const EventHeader*>(o);
      CHECK(h.timestamp == 0x777 && h.sender == 0x10000025Eull && h.options == 0 && h.attribute_length == 0 && h.event_count == 2, "orient header");
      const OrientationData& od = *reinterpret_cast<const OrientationData*>(o + 28);
      CHECK(od.size == 36 && od.type == 10 && od.options == 0 && od.depth == 0 && od.usage == 103 && od.orientation_type == 1, "orient data");
      const VendorData& v = *reinterpret_cast<const VendorData*>(o + 64);
      CHECK(v.size == 36 && v.type == 1 && v.options == 0 && v.depth == 1 && v.usage_page == 0xFF15 && v.usage == 2 && v.length == 8, "orient vendor");
      uint64_t t = 0; std::memcpy(&t, o + 92, 8);
      CHECK(t == 0x777, "orient sample time");
      bool tail = true; for (size_t i = 100; i < sizeof o; ++i) if (o[i] != 0xAA) tail = false;
      CHECK(tail, "orient wrote past entry");
    }
    for (uint32_t ori = 1; ori <= 6; ++ori) {
      CHECK(orientation_entry18(ori, 1, 2, o, sizeof o) == 100, "orientation %u", ori);
      const OrientationData& od = *reinterpret_cast<const OrientationData*>(o + 28);
      CHECK(od.usage == 100 + ori, "orientation %u usage %u", ori, od.usage);
    }
    CHECK(orientation_entry18(0, 1, 2, o, sizeof o) == 0, "orientation 0 rejected");
    CHECK(orientation_entry18(7, 1, 2, o, sizeof o) == 0, "orientation 7 rejected");
    CHECK(orientation_entry18(1, 1, 2, o, 99) == 0, "orientation cap 99 rejected");
    CHECK(orientation_entry18(1, 1, 2, o, 100) == 100, "orientation cap 100 accepted");
  }

  // ---------- 7. iOS 27 byte-for-byte against the 357 serialization ----------
  {
    uint8_t got[hidfmt::kTouchEntryMax27], want[hidfmt::kTouchEntryMax27];
    Recorder a;
    auto compare = [&](const char* tag, size_t na, size_t nb) {
      CHECK(na == nb, "27 %s: size %zu vs ref %zu", tag, na, nb);
      if (na == nb && na && std::memcmp(got, want, na) != 0) {
        size_t d = 0; while (d < na && got[d] == want[d]) ++d;
        CHECK(false, "27 %s: bytes differ at %zu (got %02x want %02x)", tag, d, got[d], want[d]);
      }
    };
    auto step27 = [&](const char* tag, uint32_t f, uint32_t phase, float x, float y, uint64_t ts, uint64_t sender) {
      const float rim = 0.02f;
      Recorder pre = a;
      bool va = a.step(f, phase, x, y);
      size_t na = va ? touch_entry27(a.st, f, phase, ts, sender, got, sizeof got) : 0;
      // reference gets the same pre-transition state (a.step clamps identically)
      ref::Finger pre_ref[5];
      for (int k = 0; k < 5; ++k) pre_ref[k] = {pre.st[k].down, pre.st[k].from_edge, pre.st[k].x, pre.st[k].y};
      size_t nb = ref::touch27(pre_ref, f, phase, x, y, rim, rim, ts, sender, want);
      bool vb = nb != 0;
      CHECK(va == vb, "27 %s: state transition %d vs ref %d", tag, va, vb);
      compare(tag, na, nb);
      // states must agree too
      for (int k = 0; k < 5; ++k)
        CHECK(a.st[k].down == pre_ref[k].down && a.st[k].from_edge == pre_ref[k].from_edge && a.st[k].x == pre_ref[k].x && a.st[k].y == pre_ref[k].y,
              "27 %s: state slot %d", tag, k);
    };
    const float coords[][2] = {{0.25f, 0.6f}, {0.0f, 1.0f}, {0.99f, 0.01f}, {0.5f, 0.5f}, {-1.0f, 2.0f}};
    for (uint32_t slot = 0; slot < 5; ++slot) {
      a = Recorder();
      const uint32_t ph[3] = {0, 1, 2};
      for (int i = 0; i < 3; ++i) {
        const float* c = coords[i % 5];
        step27("single", slot, ph[i], c[0], c[1], 0x100 + i, 0x200 + slot);
      }
    }
    a = Recorder();
    const float edge_seq[][3] = {{0, 0.5f, 0.995f}, {1, 0.5f, 0.6f}, {2, 0.5f, 0.6f}};
    for (int i = 0; i < 3; ++i)
      step27("edge", 0, static_cast<uint32_t>(edge_seq[i][0]), edge_seq[i][1], edge_seq[i][2], 0x300 + i, 0x400);
    a = Recorder();
    const struct { uint32_t f, ph; float x, y; } two[] = {
      {0, 0, 0.3f, 0.3f}, {1, 0, 0.7f, 0.7f}, {0, 1, 0.31f, 0.32f}, {1, 1, 0.69f, 0.68f},
      {1, 2, 0.69f, 0.68f}, {0, 2, 0.31f, 0.32f}, {0, 3, 0.31f, 0.32f}, {1, 0, 0.4f, 0.4f}, {1, 2, 0.4f, 0.4f},
    };
    for (size_t i = 0; i < sizeof two / sizeof two[0]; ++i)
      step27("two-finger", two[i].f, two[i].ph, two[i].x, two[i].y, 0x500 + i, 0x600);
    // orientation, all six and invalid values
    for (uint32_t ori = 0; ori <= 7; ++ori) {
      uint8_t g[200], w[200];
      size_t ng = orientation_entry27(ori, 0x999, 0x12345678ull, g, sizeof g);
      size_t nw = ref::orientation27(ori, 0x999, 0x12345678ull, w);
      CHECK(ng == nw, "27 orientation %u size %zu vs %zu", ori, ng, nw);
      if (ng == nw && ng) CHECK(std::memcmp(g, w, ng) == 0, "27 orientation %u bytes", ori);
    }
    CHECK(hidfmt::kTouchEntryMax27 == (28 + 160) * 6, "27 max size");
  }

  if (failures) { std::printf("%d FAILURES\n", failures); return 1; }
  std::printf("hidpacktest: all checks passed (iOS 18 lifecycle/edge/multi-finger/fixed-point/limits; iOS 27 byte-identical to 357)\n");
  return 0;
}
