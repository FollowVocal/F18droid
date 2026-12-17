// SPDX-License-Identifier: GPL-3.0-or-later

// DeviceTree property value decoding used by the IOKit registry reader and its callers.
// IODeviceTree u32 properties are 4 raw bytes, little endian (as the DeviceTree stores
// integers); a longer or shorter data property is not a u32 and must not be narrowed.
#pragma once
#include <cstddef>
#include <cstdint>

namespace idroid::device_tree {

// Decode a u32 property value: exactly four bytes, little endian. Anything else is rejected.
inline bool u32_from_data(const uint8_t* p, size_t len, uint32_t* out) {
  if (!p || !out || len != 4) return false;
  *out = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
         (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
  return true;
}

// Decode a numeric property to u32: reject floating-point values and any value outside
// uint32_t before narrowing. A property wider than 32 bits is not silently truncated.
inline bool u32_from_number(uint64_t num, bool is_float, uint32_t* out) {
  if (!out || is_float || num > 0xffffffffULL) return false;
  *out = static_cast<uint32_t>(num);
  return true;
}

}  // namespace idroid::device_tree
