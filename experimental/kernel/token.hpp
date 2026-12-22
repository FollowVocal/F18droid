// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 strict experiment-auth.json parser and canonical payload encoder.
#pragma once
#include <cstdint>
#include <string>
#include <vector>

namespace idroid::experimental::auth {

enum class ParseError {
  None = 0,
  JsonSyntax,
  DuplicateKey,
  UnknownField,
  MissingField,
  TypeMismatch,
  InvalidValue,
  InvalidBase64,
  InvalidSignatureLength,
  TooLarge,
};

struct Token {
  uint64_t version = 0;
  std::string purpose;
  std::string machine;
  std::string os_build;
  std::string darwin;
  std::string kernel_build_sha256;
  uint64_t experiment_generation = 0;
  uint64_t serial = 0;
  std::string nonce;
  std::string issued_at;
  std::string not_before;
  std::string expires_at;
  std::vector<std::string> permissions;
  std::string signature_b64;
  uint8_t signature[64] = {0};
  std::string canonical_payload;
  int64_t issued_epoch = 0;
  int64_t not_before_epoch = 0;
  int64_t expires_epoch = 0;
};

struct ParseResult {
  bool ok = false;
  ParseError error = ParseError::None;
  std::string detail;
  Token token;
};

struct RevocationList {
  bool ok = false;
  bool all = false;
  std::vector<uint64_t> serials;
  ParseError error = ParseError::None;
  std::string detail;
};

ParseResult parse_token(const std::string& json);
RevocationList parse_revocations(const std::string& json);
bool is_revoked(const RevocationList& list, uint64_t serial);
bool parse_iso8601_utc(const std::string& text, int64_t& epoch_seconds);

}  // namespace idroid::experimental::auth