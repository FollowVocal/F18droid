// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 real Ed25519 authorization validation, independent from production H4 gate.
#pragma once
#include <cstdint>
#include <string>
#include <vector>

#include "build_profile.hpp"
#include "token.hpp"

namespace idroid::experimental::auth {

enum class AuthStatus {
  Authorized = 0,
  MissingToken,
  CorruptedToken,
  DuplicateJsonKey,
  UnknownField,
  TypeMismatch,
  InvalidPermission,
  InvalidTokenValue,
  OwnerKeyUnconfigured,
  InvalidSignature,
  MachineMismatch,
  BuildMismatch,
  DarwinMismatch,
  KernelHashMismatch,
  GenerationMismatch,
  TokenNotYetValid,
  TokenExpired,
  TokenRevoked,
  ReplayDetected,
  RevocationListInvalid,
  ExperimentalProfileRequired,
  ProductionGateForbidden,
};

const char* auth_status_name(AuthStatus status);

struct AuthExpectations {
  bool token_present = false;
  std::string token_json;
  std::string machine;
  std::string os_build;
  std::string darwin;
  std::string kernel_build_sha256;
  uint64_t experiment_generation = 0;
  int64_t now_epoch = 0;
  bool revocation_present = false;
  RevocationList revocations;
  std::vector<std::string> used_nonces;
  bool owner_key_configured = false;
  uint8_t owner_public_key[32] = {0};
};

struct AuthEvaluation {
  bool authorized = false;
  AuthStatus status = AuthStatus::MissingToken;
  std::string detail;
  uint64_t serial = 0;
  std::string nonce;
};

AuthEvaluation evaluate_authorization(const AuthExpectations& expectations);

class ExperimentalGate {
 public:
  ExperimentalGate() = default;

  // Token can open this gate only for Experimental22G100. It never changes
  // production_h4_allowed(), which delegates to the independent production rule.
  AuthEvaluation evaluate(const AuthExpectations& expectations,
                          const h4::BuildProfile& profile);

  bool experimental_h4_allowed() const { return experimental_allowed_; }
  bool runtime_authorization() const { return experimental_allowed_; }
  bool production_h4_allowed() const { return h4::production_h4_allowed(profile_); }
  AuthStatus last_status() const { return last_status_; }
  uint64_t authorized_generation() const { return authorized_generation_; }
  uint64_t authorized_serial() const { return authorized_serial_; }
  const std::string& authorized_nonce() const { return authorized_nonce_; }

  // Refresh check: any generation drift closes the gate immediately.
  bool refresh_generation(uint64_t current_generation);
  // Deletion/revocation/expiry/identity drift/kernel fault all close here.
  void close(AuthStatus reason);
  void revoke() { close(AuthStatus::TokenRevoked); }

 private:
  h4::BuildProfile profile_;
  bool experimental_allowed_ = false;
  AuthStatus last_status_ = AuthStatus::MissingToken;
  uint64_t authorized_generation_ = 0;
  uint64_t authorized_serial_ = 0;
  std::string authorized_nonce_;
};

}  // namespace idroid::experimental::auth