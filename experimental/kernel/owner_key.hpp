// SPDX-License-Identifier: GPL-3.0-or-later
// Owner Ed25519 public key is intentionally unconfigured in R117.1.4.
// The owner private key never enters the repository, APK, kernel, logs or device.
// Unit tests pass a dedicated test public key API-side; they never generate a
// token for real experimentation.
#pragma once
#include <cstdint>

namespace idroid::experimental::owner_key {

inline constexpr bool kConfigured = false;
inline constexpr uint8_t kPublicKey[32] = {0};
inline constexpr char kFingerprint[] = "UNCONFIGURED";

}  // namespace idroid::experimental::owner_key