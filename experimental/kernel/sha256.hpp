// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 experimental SHA-256 (FIPS 180-4), no external dependency.
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <string>

namespace idroid::experimental::crypto {

std::array<uint8_t, 32> sha256(const uint8_t* data, size_t len);
std::string sha256_hex(const uint8_t* data, size_t len);
bool sha256_file_hex(const std::string& path, std::string& out_hex);

}  // namespace idroid::experimental::crypto