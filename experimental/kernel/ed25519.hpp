// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 experimental Ed25519 verification (RFC 8032), no external dependency.
#pragma once
#include <cstddef>
#include <cstdint>

namespace idroid::experimental::crypto {

// Strict RFC 8032 verification. Returns false for malformed keys/signatures,
// non-canonical encodings, small-order points and S >= L.
bool ed25519_verify(const uint8_t public_key[32], const uint8_t* message,
                    size_t message_len, const uint8_t signature[64]);

}  // namespace idroid::experimental::crypto