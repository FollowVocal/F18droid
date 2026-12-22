// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 experimental SHA-512 (FIPS 180-4), no external dependency.
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>

namespace idroid::experimental::crypto {

std::array<uint8_t, 64> sha512(const uint8_t* data, size_t len);

}  // namespace idroid::experimental::crypto