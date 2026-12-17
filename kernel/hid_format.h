// SPDX-License-Identifier: GPL-3.0-or-later
//
// HID event queue serialization for the guest systems ikernel runs: iOS 18.6.2 and iOS 27.2.1
// lay out the events an IOHIDEventService queue carries differently.  Both are verified against
// the firmware's own IOHIDEventCreateData / IOHIDEventCreateWithBytes and the queue reader
// (IOHIDEventSystemClientQueueCallback -> ___IOHIDEventCreateWithBytesHelper):
//
//   iOS 18.6.2 (round 27 probes, tests/guest/hidflat.c, hidblob.c, hidfields.c, hidprobe2/3.c):
//     * one 28-byte header per queue entry: {u64 timestamp, u64 sender, u32 options,
//       u32 attribute_length, u32 event_count}, then `event_count` event data records laid
//       out back to back (no header before the second and later records);
//     * digitizer event data is 104 bytes; x/y/z, tip/twist/barrel pressure, quality, density,
//       irregularity, major/minor radius and accuracy are 32-bit 16.16 fixed point (the
//       firmware's serializer truncates toward zero: 0.6 -> 0x9999);
//     * orientation entry: header + orientation data (36) + vendor child (28 + 8-byte time).
//   iOS 27.2.1 (how ikernel has always emitted them, verified by the project's hidparse /
//     hidblob / hidmotion tests): every event in the entry has its own 28-byte header, and
//     digitizer data is 160 bytes with double coordinates and pressures.
//
// touch_entry27 / orientation_entry27 are the exact serialization of the pre-round-27
// kernel/iokit.cpp (357); tests/host/hidpacktest.cpp checks them byte for byte against a copy
// of the old code.  The build picks a format once at startup from the root's
// SystemVersion.plist (major 18 -> iOS 18); anything else keeps the iOS 27 format.
#pragma once

#include <cstddef>
#include <cstdint>
#include <cstring>

namespace hidfmt {

// ---- sizes and constants (all little-endian on the systems ikernel runs) ----
inline constexpr size_t kHeaderSize = 28;
inline constexpr size_t kDigitizerSize18 = 104;
inline constexpr size_t kDigitizerSize27 = 160;
inline constexpr size_t kOrientationSize = 36;
inline constexpr size_t kVendorSize = 28;  // vendor-defined header before its payload
inline constexpr size_t kMaxFingers = 5;
inline constexpr size_t kTouchEntryMax = kHeaderSize + kDigitizerSize18 * (1 + kMaxFingers);       // 652
inline constexpr size_t kTouchEntryMax27 = (kHeaderSize + kDigitizerSize27) * (1 + kMaxFingers);   // 1128
inline constexpr size_t kOrientationEntrySize18 = kHeaderSize + kOrientationSize + kVendorSize + 8;        // 100
inline constexpr size_t kOrientationEntrySize27 = kHeaderSize + kOrientationSize + kHeaderSize + kVendorSize + 8;  // 128

inline constexpr uint32_t kTypeDigitizer = 11, kTypeOrientation = 10, kTypeVendorDefined = 1;
inline constexpr uint32_t kTransducerHand = 3, kTransducerFinger = 2;
inline constexpr uint32_t kOptAbsolute = 1u;
inline constexpr uint32_t kOptRange = 1u << 16, kOptTouch = 1u << 17, kOptDisplayIntegrated = 1u << 19;
inline constexpr uint32_t kEventRange = 1u, kEventTouch = 2u, kEventPosition = 4u, kEventCancel = 1u << 7,
                          kEventFromEdgeTip = 1u << 11;
inline constexpr uint32_t kDigitizerPage = 0x0D, kTouchScreenUsage = 0x04;

// ---- wire structures (packed; static_asserts below pin sizes and key offsets) ----
struct EventHeader {  // the queue entry's header, and (iOS 27) every event's header
  uint64_t timestamp;
  uint64_t sender;
  uint32_t options;
  uint32_t attribute_length;
  uint32_t event_count;
} __attribute__((packed));
static_assert(sizeof(EventHeader) == kHeaderSize);

// iOS 18.6.2 digitizer event data (IOHIDDigitizerEventData as serialized there), 104 bytes.
// Offsets and 16.16 fixed fields: see round 27 report, table "iOS 18 digitizer fields".
struct Digitizer18 {
  uint32_t size, type, options;
  uint8_t depth, reserved[3];
  int32_t x, y, z;  // 16.16
  uint32_t transducer_index, transducer_type, identity;
  uint32_t event_mask, child_event_mask, button_mask;
  int32_t tip_pressure;    // 16.16
  int32_t field56;         // 16.16; creators never write it (barrel/twist slot, see report)
  int32_t field60;         // 16.16; hand creator's 12th double / finger creator's 10th double
  uint32_t orientation_type;
  int32_t quality, density, irregularity;  // 16.16
  int32_t major_radius, minor_radius, accuracy;  // 16.16
  uint32_t generation, will_update_mask, did_update_mask;
} __attribute__((packed));
static_assert(sizeof(Digitizer18) == kDigitizerSize18);
static_assert(offsetof(Digitizer18, type) == 4 && offsetof(Digitizer18, options) == 8);
static_assert(offsetof(Digitizer18, depth) == 12);
static_assert(offsetof(Digitizer18, x) == 16 && offsetof(Digitizer18, y) == 20 && offsetof(Digitizer18, z) == 24);
static_assert(offsetof(Digitizer18, transducer_index) == 28 && offsetof(Digitizer18, transducer_type) == 32 &&
              offsetof(Digitizer18, identity) == 36);
static_assert(offsetof(Digitizer18, event_mask) == 40 && offsetof(Digitizer18, child_event_mask) == 44 &&
              offsetof(Digitizer18, button_mask) == 48);
static_assert(offsetof(Digitizer18, tip_pressure) == 52 && offsetof(Digitizer18, field56) == 56 &&
              offsetof(Digitizer18, field60) == 60);
static_assert(offsetof(Digitizer18, orientation_type) == 64);
static_assert(offsetof(Digitizer18, quality) == 68 && offsetof(Digitizer18, density) == 72 &&
              offsetof(Digitizer18, irregularity) == 76);
static_assert(offsetof(Digitizer18, major_radius) == 80 && offsetof(Digitizer18, minor_radius) == 84 &&
              offsetof(Digitizer18, accuracy) == 88);
static_assert(offsetof(Digitizer18, generation) == 92 && offsetof(Digitizer18, will_update_mask) == 96 &&
              offsetof(Digitizer18, did_update_mask) == 100);

// iOS 27.2.1 digitizer event data, as 357 has always written it (160 bytes, double values).
struct Digitizer27 {
  uint32_t size, type, options;
  uint8_t depth, reserved[3];
  double x, y, z;
  uint32_t transducer_index, transducer_type, identity, event_mask, child_event_mask, button_mask;
  double tip_pressure, barrel_pressure, twist;
  uint32_t orientation_type, pad;
  double quality, density, irregularity, major_radius, minor_radius, accuracy;
  uint32_t generation, will_update_mask, did_update_mask, pad2;
} __attribute__((packed));
static_assert(sizeof(Digitizer27) == kDigitizerSize27);

struct OrientationData {  // 36 bytes, the same in both systems
  uint32_t size, type, options;
  uint8_t depth, reserved[3];
  uint32_t usage, unused[3];
  uint32_t orientation_type;
} __attribute__((packed));
static_assert(sizeof(OrientationData) == kOrientationSize);

struct VendorData {  // vendor-defined event data header (the payload follows it)
  uint32_t size, type, options;
  uint8_t depth, reserved[3];
  uint16_t usage_page, usage;
  uint32_t version, length;
} __attribute__((packed));
static_assert(sizeof(VendorData) == kVendorSize);

// ---- touch state (the same transition rules as the iOS 27 code path) ----
struct TouchFinger {
  bool down = false;
  bool from_edge = false;
  float x = 0.f, y = 0.f;
};

// 16.16 fixed point the way the iOS 18 firmware serializes it: truncation toward zero
// (0.6 -> 0x9999), clamped to [lo, hi]; NaN becomes 0, infinities clamp.
inline int32_t fixed16(double v, double lo, double hi) noexcept {
  if (v != v) return 0;  // NaN
  if (v < lo) v = lo;
  if (v > hi) v = hi;
  // keep the product representable in int32 (|v| < 32768)
  if (v > 32767.0) v = 32767.0;
  if (v < -32768.0) v = -32768.0;
  return static_cast<int32_t>(v * 65536.0);
}

// Applies one transition of a finger to the state, with the semantics of the old
// touch_from_host (357): invalid finger/phase, a second down, or a move/up with no contact
// are ignored; coordinates are clamped to the panel; the edge flag is set by the down sample
// and kept to the lift.  Returns false when the transition is ignored.
inline bool touch_state_update(TouchFinger st[kMaxFingers], uint32_t finger, uint32_t phase, float x, float y,
                               float rim_x, float rim_y) noexcept {
  if (finger >= kMaxFingers || phase > 3) return false;
  TouchFinger& f = st[finger];
  if ((phase == 0) == f.down) return false;
  f.x = x < 0 ? 0 : x > 1 ? 1 : x;
  f.y = y < 0 ? 0 : y > 1 ? 1 : y;
  f.down = phase < 2;
  if (phase == 0) f.from_edge = f.x < rim_x || f.x > 1 - rim_x || f.y < rim_y || f.y > 1 - rim_y;
  return true;
}

namespace detail {
// The fingers a touch entry carries, in slot order: each contact that is down, plus the
// finger this transition is about (so its lift is reported).
inline uint32_t touch_fingers(const TouchFinger st[kMaxFingers], uint32_t finger, uint32_t which[kMaxFingers],
                              uint32_t* active) noexcept {
  uint32_t count = 0, down = 0;
  for (uint32_t k = 0; k < kMaxFingers; ++k) {
    if (!st[k].down && k != finger) continue;
    if (st[k].down) ++down;
    which[count++] = k;
  }
  *active = down;
  return count;
}
inline uint32_t touch_change(const TouchFinger st[kMaxFingers], uint32_t finger, uint32_t phase) noexcept {
  uint32_t change = phase == 1 ? kEventPosition : (kEventRange | kEventTouch);
  if (phase == 3) change |= kEventCancel;
  if (st[finger].from_edge) change |= kEventFromEdgeTip;
  return change;
}
}  // namespace detail

// iOS 18: header(event_count = 1 + fingers) then hand and finger data back to back.
inline size_t touch_entry18(const TouchFinger st[kMaxFingers], uint32_t finger, uint32_t phase, uint64_t timestamp,
                            uint64_t sender, uint8_t* out, size_t cap) noexcept {
  if (finger >= kMaxFingers || phase > 3 || !out) return 0;
  const uint32_t change = detail::touch_change(st, finger, phase);
  uint32_t which[kMaxFingers];
  uint32_t active = 0;
  const uint32_t fingers = detail::touch_fingers(st, finger, which, &active);
  const uint32_t n = 1 + fingers;
  const size_t size = kHeaderSize + static_cast<size_t>(n) * kDigitizerSize18;
  if (n > 1 + kMaxFingers || size > cap || size > kTouchEntryMax) return 0;

  EventHeader h{};
  h.timestamp = timestamp;
  h.sender = sender;
  h.options = kOptAbsolute | (active ? (kOptRange | kOptTouch) : 0u);
  h.attribute_length = 0;
  h.event_count = n;

  Digitizer18 hand{};
  hand.size = kDigitizerSize18;
  hand.type = kTypeDigitizer;
  hand.options = h.options | kOptDisplayIntegrated;
  hand.depth = 0;
  hand.x = fixed16(st[finger].x, 0.0, 1.0);
  hand.y = fixed16(st[finger].y, 0.0, 1.0);
  hand.z = 0;
  hand.transducer_index = 0;
  hand.transducer_type = kTransducerHand;
  hand.identity = 0;
  hand.event_mask = change & ~kEventFromEdgeTip;
  hand.child_event_mask = 0;
  hand.button_mask = 0;

  size_t off = kHeaderSize;
  std::memcpy(out, &h, sizeof h);
  off += kDigitizerSize18;  // reserve the hand's place; written after its child mask is known

  for (uint32_t i = 0; i < fingers; ++i) {
    const uint32_t k = which[i];
    Digitizer18 f{};
    f.size = kDigitizerSize18;
    f.type = kTypeDigitizer;
    f.options = kOptAbsolute | (st[k].down ? (kOptRange | kOptTouch) : 0u);
    f.depth = 1;
    f.x = fixed16(st[k].x, 0.0, 1.0);
    f.y = fixed16(st[k].y, 0.0, 1.0);
    f.z = 0;
    f.transducer_index = k + 1;
    f.transducer_type = kTransducerFinger;
    f.identity = k + 2;
    f.event_mask = k == finger ? change : 0u;
    f.orientation_type = 2;  // what the firmware's finger events carry
    f.quality = f.density = f.irregularity = fixed16(1.0, 0.0, 32767.0);
    f.major_radius = f.minor_radius = fixed16(5.0, 0.0, 32767.0);
    hand.child_event_mask |= f.event_mask;
    std::memcpy(out + off, &f, sizeof f);
    off += kDigitizerSize18;
  }
  std::memcpy(out + kHeaderSize, &hand, sizeof hand);
  return size;
}

// iOS 27: the exact bytes 357 emits (a 28-byte header and 160-byte data per event).
inline size_t touch_entry27(const TouchFinger st[kMaxFingers], uint32_t finger, uint32_t phase, uint64_t timestamp,
                            uint64_t sender, uint8_t* out, size_t cap) noexcept {
  if (finger >= kMaxFingers || phase > 3 || !out) return 0;
  const uint32_t change = detail::touch_change(st, finger, phase);
  uint32_t which[kMaxFingers];
  uint32_t active = 0;
  const uint32_t fingers = detail::touch_fingers(st, finger, which, &active);
  const uint32_t n = 1 + fingers;
  const size_t size = (kHeaderSize + kDigitizerSize27) * static_cast<size_t>(n);
  if (n > 1 + kMaxFingers || size > cap || size > kTouchEntryMax27) return 0;

  EventHeader head{};
  head.timestamp = timestamp;
  head.sender = sender;
  head.options = kOptAbsolute | (active ? (kOptRange | kOptTouch) : 0u);
  head.attribute_length = 0;
  head.event_count = n;

  // The hand event: its header has head.options; its data has the display-integrated option.
  Digitizer27 hand{};
  hand.size = kDigitizerSize27;
  hand.type = kTypeDigitizer;
  hand.options = head.options | kOptDisplayIntegrated;
  hand.depth = 0;
  hand.x = st[finger].x;
  hand.y = st[finger].y;
  hand.z = 0;
  hand.transducer_index = 0;
  hand.transducer_type = kTransducerHand;
  hand.identity = 0;
  hand.event_mask = change & ~kEventFromEdgeTip;
  hand.child_event_mask = 0;
  hand.button_mask = 0;

  size_t off = 0;
  std::memcpy(out, &head, sizeof head);
  off += kHeaderSize;
  off += kDigitizerSize27;  // hand data written after its child mask is known

  for (uint32_t i = 0; i < fingers; ++i) {
    const uint32_t k = which[i];
    Digitizer27 e{};
    e.size = kDigitizerSize27;
    e.type = kTypeDigitizer;
    e.options = kOptAbsolute | (st[k].down ? (kOptRange | kOptTouch) : 0u);
    e.depth = 1;
    e.x = st[k].x;
    e.y = st[k].y;
    e.z = 0;
    e.transducer_index = k + 1;
    e.transducer_type = kTransducerFinger;
    e.identity = k + 2;
    e.event_mask = k == finger ? change : 0u;
    e.orientation_type = 2;
    e.quality = e.density = e.irregularity = 1.0;
    e.major_radius = e.minor_radius = 5.0;
    hand.child_event_mask |= e.event_mask;
    EventHeader fh = head;  // each event's own header; finger headers carry the finger's options
    fh.options = e.options;
    std::memcpy(out + off, &fh, sizeof fh);
    off += kHeaderSize;
    std::memcpy(out + off, &e, sizeof e);
    off += kDigitizerSize27;
  }
  std::memcpy(out + kHeaderSize, &hand, sizeof hand);
  return size;
}

// iOS 18: header(event_count = 2) + orientation data (36) + vendor child (28 + 8-byte time).
inline size_t orientation_entry18(uint32_t orientation, uint64_t timestamp, uint64_t sender, uint8_t* out,
                                  size_t cap) noexcept {
  if (orientation < 1 || orientation > 6 || !out || cap < kOrientationEntrySize18) return 0;
  EventHeader h{};
  h.timestamp = timestamp;
  h.sender = sender;
  h.options = 0;
  h.attribute_length = 0;
  h.event_count = 2;
  OrientationData o{};
  o.size = kOrientationSize;
  o.type = kTypeOrientation;
  o.options = 0;
  o.depth = 0;
  o.usage = 100 + orientation;
  o.orientation_type = 1;
  VendorData v{};
  v.size = static_cast<uint32_t>(kVendorSize + sizeof(uint64_t));
  v.type = kTypeVendorDefined;
  v.options = 0;
  v.depth = 1;
  v.usage_page = 0xFF15;
  v.usage = 2;
  v.version = 0;
  v.length = sizeof(uint64_t);
  const uint64_t time = timestamp;
  std::memcpy(out, &h, sizeof h);
  std::memcpy(out + kHeaderSize, &o, sizeof o);
  std::memcpy(out + kHeaderSize + kOrientationSize, &v, sizeof v);
  std::memcpy(out + kHeaderSize + kOrientationSize + kVendorSize, &time, sizeof time);
  return kOrientationEntrySize18;
}

// iOS 27: the exact 128 bytes 357 emits (header, orientation data, child header, vendor, time).
inline size_t orientation_entry27(uint32_t orientation, uint64_t timestamp, uint64_t sender, uint8_t* out,
                                  size_t cap) noexcept {
  if (orientation < 1 || orientation > 6 || !out || cap < kOrientationEntrySize27) return 0;
  EventHeader h{};
  h.timestamp = timestamp;
  h.sender = sender;
  h.options = 0;
  h.attribute_length = 0;
  h.event_count = 2;
  EventHeader child = h;
  child.event_count = 1;
  OrientationData o{};
  o.size = kOrientationSize;
  o.type = kTypeOrientation;
  o.options = 0;
  o.depth = 0;
  o.usage = 100 + orientation;
  o.orientation_type = 1;
  VendorData v{};
  v.size = static_cast<uint32_t>(kVendorSize + sizeof(uint64_t));
  v.type = kTypeVendorDefined;
  v.options = 0;
  v.depth = 1;
  v.usage_page = 0xFF15;
  v.usage = 2;
  v.version = 0;
  v.length = sizeof(uint64_t);
  const uint64_t time = timestamp;
  size_t off = 0;
  std::memcpy(out + off, &h, sizeof h);
  off += kHeaderSize;
  std::memcpy(out + off, &o, sizeof o);
  off += kOrientationSize;
  std::memcpy(out + off, &child, sizeof child);
  off += kHeaderSize;
  std::memcpy(out + off, &v, sizeof v);
  off += kVendorSize;
  std::memcpy(out + off, &time, sizeof time);
  return off + sizeof time;
}

}  // namespace hidfmt
