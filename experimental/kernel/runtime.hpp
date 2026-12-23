// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4C experimental kernel runtime validation state machine. Never opens
// H4 hardware and never upgrades H4/transport state automatically.
#pragma once
#include <cstdint>
#include <string>

namespace idroid::experimental::runtime {

struct GuestIdentity {
  bool valid = false;
  std::string machine;
  std::string version;
  std::string build;
  std::string darwin;
  std::string board;
  std::string status = "identity_missing";
};

struct BootEvaluation {
  // State machine flags (ordered, never auto-upgraded):
  bool kernel_validated = false;        // EXPERIMENTAL_KERNEL_VALIDATED
  bool guest_boot_allowed = false;      // GUEST_BOOT_ALLOWED
  bool runtime_authorization = false;   // alias of guest_boot_allowed; false => terminate
  bool experimental_h4_allowed = false; // EXPERIMENTAL_H4_AUTHORIZED (token + nonce)
  bool transport_enabled = false;       // TRANSPORT_ENABLED: always false in this round
  bool production_h4_allowed = false;
  bool manifest_valid = false;
  bool kernel_hash_match = false;
  bool host_hash_match = false;
  bool guest_identity_valid = false;
  bool generation_valid = false;
  uint64_t generation = 0;
  std::string state = "FAIL_CLOSED";
  std::string reason;
  std::string profile_identity;
  std::string manifest_status;
  std::string guest_identity_status;
  std::string token_status;
};

// Parse the Guest identity from the verified Guest root only. Arguments and
// environment variables are never consulted.
GuestIdentity parse_guest_identity(const std::string& root_dir);

// Strict state file: {"experiment_generation":N,"high_water":N}; missing or
// corrupt returns 0 (fail closed, never auto-reset to 1).
uint64_t read_generation_state(const std::string& home_dir);

// host_apk_path is the trusted Host APK path passed by Host (--host-apk).
BootEvaluation evaluate_boot(const std::string& home_dir, const std::string& root_dir,
                             const std::string& self_exe_path,
                             const std::string& host_apk_path);

// Backward-compatible overload: without a host APK path host binding fails closed.
BootEvaluation evaluate_boot(const std::string& home_dir, const std::string& root_dir,
                             const std::string& self_exe_path);

#ifdef IDROID_EXPERIMENTAL_TEST
// Test-only API; production builds do not compile this symbol. Tests use an
// ephemeral test public key, never a real owner key or real token.
void set_test_owner_key(const uint8_t key[32], bool configured);
void reset_test_owner_key();
#endif

}  // namespace idroid::experimental::runtime