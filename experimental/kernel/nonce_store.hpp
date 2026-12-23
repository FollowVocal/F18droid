// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4C persistent nonce reservation file. Host reserves a nonce atomically
// before launch; the Experimental Kernel validates its binding to generation and
// kernel SHA-256, then atomically changes reserved -> consumed. Corruption or a
// missing record fails closed. The file is shared by Host and Kernel.
#pragma once
#include <cstdint>
#include <string>

namespace idroid::experimental::runtime {

// Returns true only when a matching reserved record was atomically consumed.
// On failure status is one of: nonce_not_reserved, nonce_store_corrupt,
// nonce_store_io, replay_detected, nonce_binding_mismatch.
bool consume_reserved_nonce(const std::string& path, const std::string& nonce,
                            uint64_t generation, const std::string& kernel_sha256,
                            std::string& status);

// Read-only validation used by tests and diagnostics.
bool nonce_is_reserved(const std::string& path, const std::string& nonce,
                       uint64_t generation, const std::string& kernel_sha256,
                       std::string& status);

}  // namespace idroid::experimental::runtime