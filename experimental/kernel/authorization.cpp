// SPDX-License-Identifier: GPL-3.0-or-later
#include "authorization.hpp"

#include <algorithm>
#include <cstring>

#include "ed25519.hpp"

namespace idroid::experimental::auth {
namespace {

bool all_zero(const uint8_t* p, size_t n) {
  for (size_t i = 0; i < n; ++i)
    if (p[i]) return false;
  return true;
}

AuthStatus map_parse_error(ParseError e, const std::string& detail) {
  switch (e) {
    case ParseError::DuplicateKey: return AuthStatus::DuplicateJsonKey;
    case ParseError::UnknownField: return AuthStatus::UnknownField;
    case ParseError::TypeMismatch: return AuthStatus::TypeMismatch;
    case ParseError::InvalidValue:
      if (detail.find("permission") != std::string::npos) return AuthStatus::InvalidPermission;
      return AuthStatus::InvalidTokenValue;
    case ParseError::None: return AuthStatus::Authorized;
    default: return AuthStatus::CorruptedToken;
  }
}

}  // namespace

const char* auth_status_name(AuthStatus s) {
  switch (s) {
    case AuthStatus::Authorized: return "authorized";
    case AuthStatus::MissingToken: return "missing_token";
    case AuthStatus::CorruptedToken: return "corrupted_token";
    case AuthStatus::DuplicateJsonKey: return "duplicate_json_key";
    case AuthStatus::UnknownField: return "unknown_field";
    case AuthStatus::TypeMismatch: return "type_mismatch";
    case AuthStatus::InvalidPermission: return "invalid_permission";
    case AuthStatus::InvalidTokenValue: return "invalid_token_value";
    case AuthStatus::OwnerKeyUnconfigured: return "owner_key_unconfigured";
    case AuthStatus::InvalidSignature: return "invalid_signature";
    case AuthStatus::MachineMismatch: return "machine_mismatch";
    case AuthStatus::BuildMismatch: return "build_mismatch";
    case AuthStatus::DarwinMismatch: return "darwin_mismatch";
    case AuthStatus::KernelHashMismatch: return "kernel_hash_mismatch";
    case AuthStatus::GenerationMismatch: return "generation_mismatch";
    case AuthStatus::TokenNotYetValid: return "token_not_yet_valid";
    case AuthStatus::TokenExpired: return "token_expired";
    case AuthStatus::TokenRevoked: return "token_revoked";
    case AuthStatus::ReplayDetected: return "replay_detected";
    case AuthStatus::RevocationListInvalid: return "revocation_list_invalid";
    case AuthStatus::ExperimentalProfileRequired: return "experimental_profile_required";
    case AuthStatus::ProductionGateForbidden: return "production_gate_forbidden";
  }
  return "unknown";
}

AuthEvaluation evaluate_authorization(const AuthExpectations& ex) {
  AuthEvaluation out;
  if (!ex.token_present) {
    out.status = AuthStatus::MissingToken;
    out.detail = "token file absent";
    return out;
  }
  ParseResult parsed = parse_token(ex.token_json);
  if (!parsed.ok) {
    out.status = map_parse_error(parsed.error, parsed.detail);
    out.detail = parsed.detail;
    return out;
  }
  const Token& t = parsed.token;
  out.serial = t.serial;
  out.nonce = t.nonce;

  if (!ex.owner_key_configured || all_zero(ex.owner_public_key, 32)) {
    out.status = AuthStatus::OwnerKeyUnconfigured;
    out.detail = "owner public key is unconfigured; fail closed";
    return out;
  }
  if (!crypto::ed25519_verify(
          ex.owner_public_key,
          reinterpret_cast<const uint8_t*>(t.canonical_payload.data()),
          t.canonical_payload.size(), t.signature)) {
    out.status = AuthStatus::InvalidSignature;
    out.detail = "Ed25519 verification failed";
    return out;
  }
  if (t.machine != "iPhone14,7" || ex.machine != t.machine) {
    out.status = AuthStatus::MachineMismatch;
    out.detail = "machine mismatch";
    return out;
  }
  if (t.os_build != "22G100" || ex.os_build != t.os_build) {
    out.status = AuthStatus::BuildMismatch;
    out.detail = "os_build mismatch";
    return out;
  }
  if (t.darwin != "24.6.0" || ex.darwin != t.darwin) {
    out.status = AuthStatus::DarwinMismatch;
    out.detail = "darwin mismatch";
    return out;
  }
  if (t.kernel_build_sha256 != ex.kernel_build_sha256) {
    out.status = AuthStatus::KernelHashMismatch;
    out.detail = "kernel build sha256 mismatch";
    return out;
  }
  if (t.experiment_generation != ex.experiment_generation) {
    out.status = AuthStatus::GenerationMismatch;
    out.detail = "experiment generation mismatch";
    return out;
  }
  if (ex.now_epoch < t.not_before_epoch) {
    out.status = AuthStatus::TokenNotYetValid;
    out.detail = "now < not_before";
    return out;
  }
  if (ex.now_epoch >= t.expires_epoch) {
    out.status = AuthStatus::TokenExpired;
    out.detail = "now >= expires_at";
    return out;
  }
  if (ex.revocation_present) {
    if (!ex.revocations.ok) {
      out.status = AuthStatus::RevocationListInvalid;
      out.detail = "revocation file malformed; fail closed";
      return out;
    }
    if (is_revoked(ex.revocations, t.serial)) {
      out.status = AuthStatus::TokenRevoked;
      out.detail = "serial revoked";
      return out;
    }
  }
  if (std::find(ex.used_nonces.begin(), ex.used_nonces.end(), t.nonce) != ex.used_nonces.end()) {
    out.status = AuthStatus::ReplayDetected;
    out.detail = "nonce already used";
    return out;
  }
  out.authorized = true;
  out.status = AuthStatus::Authorized;
  out.detail = "authorized";
  return out;
}

AuthEvaluation ExperimentalGate::evaluate(const AuthExpectations& ex,
                                         const h4::BuildProfile& profile) {
  profile_ = profile;
  experimental_allowed_ = false;
  authorized_generation_ = 0;
  authorized_serial_ = 0;
  authorized_nonce_.clear();

  AuthEvaluation eval = evaluate_authorization(ex);
  last_status_ = eval.status;
  if (!eval.authorized) return eval;
  if (!profile.valid || profile.identity != h4::BuildIdentity::Experimental22G100 ||
      !profile.h4_experimental_compiled || profile.h4_production_approved) {
    eval.authorized = false;
    eval.status = AuthStatus::ExperimentalProfileRequired;
    eval.detail = "experimental 22G100 profile required";
    last_status_ = eval.status;
    return eval;
  }
  experimental_allowed_ = true;
  authorized_generation_ = ex.experiment_generation;
  authorized_serial_ = eval.serial;
  authorized_nonce_ = eval.nonce;
  last_status_ = AuthStatus::Authorized;
  return eval;
}

bool ExperimentalGate::refresh_generation(uint64_t current_generation) {
  if (!experimental_allowed_) return false;
  if (current_generation != authorized_generation_) {
    close(AuthStatus::GenerationMismatch);
    return false;
  }
  return true;
}

void ExperimentalGate::close(AuthStatus reason) {
  experimental_allowed_ = false;
  last_status_ = reason;
  authorized_nonce_.clear();
}

}  // namespace idroid::experimental::auth