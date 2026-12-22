// SPDX-License-Identifier: GPL-3.0-or-later
#include "token.hpp"

#include <algorithm>
#include <cctype>
#include <cstring>
#include <utility>

namespace idroid::experimental::auth {
namespace {

struct Json {
  enum class Type { Null, Bool, Int, String, Array, Object } type = Type::Null;
  bool boolean = false;
  uint64_t integer = 0;
  std::string string;
  std::vector<Json> array;
  std::vector<std::pair<std::string, Json>> object;
};

class Parser {
 public:
  explicit Parser(const std::string& s) : s_(s) {}

  bool parse(Json& out, ParseError& err, std::string& detail) {
    err_ = ParseError::None;
    skip_ws();
    if (!parse_value(out, 0)) {
      err = err_;
      detail = detail_;
      return false;
    }
    skip_ws();
    if (pos_ != s_.size()) {
      err = ParseError::JsonSyntax;
      detail = "trailing characters";
      return false;
    }
    err = ParseError::None;
    return true;
  }

 private:
  const std::string& s_;
  size_t pos_ = 0;
  ParseError err_ = ParseError::None;
  std::string detail_;

  bool fail(ParseError e, const char* d) {
    if (err_ == ParseError::None) {
      err_ = e;
      detail_ = d;
    }
    return false;
  }
  void skip_ws() {
    while (pos_ < s_.size() &&
           (s_[pos_] == ' ' || s_[pos_] == '\t' || s_[pos_] == '\n' || s_[pos_] == '\r'))
      ++pos_;
  }
  bool literal(const char* lit) {
    size_t n = strlen(lit);
    if (s_.compare(pos_, n, lit) != 0) return false;
    pos_ += n;
    return true;
  }
  bool parse_string(std::string& out) {
    if (pos_ >= s_.size() || s_[pos_] != '"') return fail(ParseError::JsonSyntax, "expected string");
    ++pos_;
    out.clear();
    while (pos_ < s_.size()) {
      unsigned char c = static_cast<unsigned char>(s_[pos_++]);
      if (c == '"') return true;
      if (c < 0x20) return fail(ParseError::JsonSyntax, "control character in string");
      if (c != '\\') {
        if (c >= 0x80) return fail(ParseError::InvalidValue, "non-ascii string not allowed");
        out.push_back(static_cast<char>(c));
        continue;
      }
      if (pos_ >= s_.size()) return fail(ParseError::JsonSyntax, "unfinished escape");
      char e = s_[pos_++];
      switch (e) {
        case '"': out.push_back('"'); break;
        case '\\': out.push_back('\\'); break;
        case '/': out.push_back('/'); break;
        case 'b': out.push_back('\b'); break;
        case 'f': out.push_back('\f'); break;
        case 'n': out.push_back('\n'); break;
        case 'r': out.push_back('\r'); break;
        case 't': out.push_back('\t'); break;
        case 'u': {
          if (pos_ + 4 > s_.size()) return fail(ParseError::JsonSyntax, "short unicode escape");
          unsigned v = 0;
          for (int i = 0; i < 4; ++i) {
            char h = s_[pos_++];
            v <<= 4;
            if (h >= '0' && h <= '9') v |= static_cast<unsigned>(h - '0');
            else if (h >= 'a' && h <= 'f') v |= static_cast<unsigned>(h - 'a' + 10);
            else if (h >= 'A' && h <= 'F') v |= static_cast<unsigned>(h - 'A' + 10);
            else return fail(ParseError::JsonSyntax, "bad unicode escape");
          }
          if (v == 0 || v > 0x7f) return fail(ParseError::InvalidValue, "non-ascii unicode escape");
          out.push_back(static_cast<char>(v));
          break;
        }
        default: return fail(ParseError::JsonSyntax, "bad escape");
      }
    }
    return fail(ParseError::JsonSyntax, "unterminated string");
  }
  bool parse_uint(uint64_t& out) {
    if (pos_ >= s_.size() || s_[pos_] < '0' || s_[pos_] > '9')
      return fail(ParseError::TypeMismatch, "expected unsigned integer");
    if (s_[pos_] == '0' && pos_ + 1 < s_.size() && s_[pos_ + 1] >= '0' && s_[pos_ + 1] <= '9')
      return fail(ParseError::InvalidValue, "leading zero");
    uint64_t v = 0;
    while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') {
      uint64_t d = static_cast<uint64_t>(s_[pos_++] - '0');
      if (v > (UINT64_MAX - d) / 10) return fail(ParseError::InvalidValue, "integer overflow");
      v = v * 10 + d;
    }
    if (pos_ < s_.size() && (s_[pos_] == '.' || s_[pos_] == 'e' || s_[pos_] == 'E'))
      return fail(ParseError::TypeMismatch, "non-integer number");
    out = v;
    return true;
  }
  bool parse_value(Json& v, int depth) {
    if (depth > 6) return fail(ParseError::TooLarge, "nesting too deep");
    skip_ws();
    if (pos_ >= s_.size()) return fail(ParseError::JsonSyntax, "unexpected end");
    char c = s_[pos_];
    if (c == '"') {
      v.type = Json::Type::String;
      return parse_string(v.string);
    }
    if (c == '{') {
      ++pos_;
      v.type = Json::Type::Object;
      skip_ws();
      if (pos_ < s_.size() && s_[pos_] == '}') { ++pos_; return true; }
      for (;;) {
        std::string key;
        skip_ws();
        if (!parse_string(key)) return false;
        for (const auto& kv : v.object)
          if (kv.first == key) return fail(ParseError::DuplicateKey, "duplicate JSON key");
        skip_ws();
        if (pos_ >= s_.size() || s_[pos_] != ':') return fail(ParseError::JsonSyntax, "expected ':'");
        ++pos_;
        Json child;
        if (!parse_value(child, depth + 1)) return false;
        v.object.emplace_back(std::move(key), std::move(child));
        skip_ws();
        if (pos_ < s_.size() && s_[pos_] == ',') { ++pos_; continue; }
        if (pos_ < s_.size() && s_[pos_] == '}') { ++pos_; return true; }
        return fail(ParseError::JsonSyntax, "expected ',' or '}'");
      }
    }
    if (c == '[') {
      ++pos_;
      v.type = Json::Type::Array;
      skip_ws();
      if (pos_ < s_.size() && s_[pos_] == ']') { ++pos_; return true; }
      for (;;) {
        Json child;
        if (!parse_value(child, depth + 1)) return false;
        v.array.push_back(std::move(child));
        skip_ws();
        if (pos_ < s_.size() && s_[pos_] == ',') { ++pos_; continue; }
        if (pos_ < s_.size() && s_[pos_] == ']') { ++pos_; return true; }
        return fail(ParseError::JsonSyntax, "expected ',' or ']'");
      }
    }
    if (literal("true")) { v.type = Json::Type::Bool; v.boolean = true; return true; }
    if (literal("false")) { v.type = Json::Type::Bool; v.boolean = false; return true; }
    if (literal("null")) { v.type = Json::Type::Null; return true; }
    if (c >= '0' && c <= '9') {
      v.type = Json::Type::Int;
      return parse_uint(v.integer);
    }
    return fail(ParseError::JsonSyntax, "unexpected token");
  }
};

const Json* find(const Json& obj, const char* key) {
  for (const auto& kv : obj.object)
    if (kv.first == key) return &kv.second;
  return nullptr;
}

bool all_hex_lower64(const std::string& s) {
  if (s.size() != 64) return false;
  for (char c : s)
    if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
  return true;
}

bool valid_nonce(const std::string& s) {
  if (s.size() < 8 || s.size() > 128) return false;
  for (char c : s) {
    if (!(std::isalnum(static_cast<unsigned char>(c)) || c == '-' || c == '_' || c == '.' || c == ':'))
      return false;
  }
  return true;
}

int b64val(char c) {
  if (c >= 'A' && c <= 'Z') return c - 'A';
  if (c >= 'a' && c <= 'z') return c - 'a' + 26;
  if (c >= '0' && c <= '9') return c - '0' + 52;
  if (c == '+') return 62;
  if (c == '/') return 63;
  return -1;
}

bool b64_decode_exact(const std::string& in, uint8_t* out, size_t expected) {
  if (in.size() % 4 != 0 || in.empty()) return false;
  if (in.size() != ((expected + 2) / 3) * 4) return false;
  std::vector<uint8_t> decoded;
  decoded.reserve((in.size() / 4) * 3);
  for (size_t i = 0; i < in.size(); i += 4) {
    int v[4];
    int pad = 0;
    for (int j = 0; j < 4; ++j) {
      char c = in[i + j];
      if (c == '=') {
        if (i + 4 != in.size() || j < 2) return false;
        pad = 4 - j;
        v[j] = 0;
        for (int k = j + 1; k < 4; ++k)
          if (in[i + k] != '=') return false;
        break;
      }
      v[j] = b64val(c);
      if (v[j] < 0) return false;
    }
    uint32_t triple = (static_cast<uint32_t>(v[0]) << 18) |
                      (static_cast<uint32_t>(v[1]) << 12) |
                      (static_cast<uint32_t>(v[2]) << 6) |
                      static_cast<uint32_t>(v[3]);
    decoded.push_back(static_cast<uint8_t>(triple >> 16));
    if (pad < 2) decoded.push_back(static_cast<uint8_t>(triple >> 8));
    if (pad < 1) decoded.push_back(static_cast<uint8_t>(triple));
  }
  if (decoded.size() != expected) return false;
  // Reject non-canonical padding bits by re-encoding.
  static const char* tab = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  std::string re;
  for (size_t i = 0; i < decoded.size(); i += 3) {
    uint32_t n = static_cast<uint32_t>(decoded[i]) << 16;
    if (i + 1 < decoded.size()) n |= static_cast<uint32_t>(decoded[i + 1]) << 8;
    if (i + 2 < decoded.size()) n |= decoded[i + 2];
    re.push_back(tab[(n >> 18) & 63]);
    re.push_back(tab[(n >> 12) & 63]);
    re.push_back(i + 1 < decoded.size() ? tab[(n >> 6) & 63] : '=');
    re.push_back(i + 2 < decoded.size() ? tab[n & 63] : '=');
  }
  if (re != in) return false;
  memcpy(out, decoded.data(), expected);
  return true;
}

std::string json_escape(const std::string& s) {
  std::string out = "\"";
  for (char c : s) {
    if (c == '"' || c == '\\') { out.push_back('\\'); out.push_back(c); }
    else if (static_cast<unsigned char>(c) < 0x20) {
      static const char* hex = "0123456789abcdef";
      out += "\\u00";
      out.push_back(hex[(static_cast<unsigned char>(c) >> 4) & 0xf]);
      out.push_back(hex[static_cast<unsigned char>(c) & 0xf]);
    } else out.push_back(c);
  }
  out.push_back('"');
  return out;
}

int64_t days_from_civil(int y, unsigned m, unsigned d) {
  y -= m <= 2;
  const int era = (y >= 0 ? y : y - 399) / 400;
  const unsigned yoe = static_cast<unsigned>(y - era * 400);
  const unsigned doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
  const unsigned doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
  return static_cast<int64_t>(era) * 146097 + static_cast<int64_t>(doe) - 719468;
}

bool leap(int y) { return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0; }

}  // namespace

bool parse_iso8601_utc(const std::string& t, int64_t& epoch) {
  if (t.size() != 20 || t[4] != '-' || t[7] != '-' || t[10] != 'T' || t[13] != ':' ||
      t[16] != ':' || t[19] != 'Z')
    return false;
  auto dig = [&](size_t a, size_t n, int& v) {
    v = 0;
    for (size_t i = 0; i < n; ++i) {
      char c = t[a + i];
      if (c < '0' || c > '9') return false;
      v = v * 10 + (c - '0');
    }
    return true;
  };
  int Y, M, D, h, m, s;
  if (!dig(0, 4, Y) || !dig(5, 2, M) || !dig(8, 2, D) || !dig(11, 2, h) ||
      !dig(14, 2, m) || !dig(17, 2, s))
    return false;
  if (Y < 2020 || Y > 2100 || M < 1 || M > 12 || D < 1 || h > 23 || m > 59 || s > 59)
    return false;
  static const int mdays[12] = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
  int maxd = mdays[M - 1] + (M == 2 && leap(Y) ? 1 : 0);
  if (D > maxd) return false;
  epoch = days_from_civil(Y, static_cast<unsigned>(M), static_cast<unsigned>(D)) * 86400LL +
          h * 3600LL + m * 60LL + s;
  return true;
}

ParseResult parse_token(const std::string& json) {
  ParseResult res;
  if (json.size() > 16384) {
    res.error = ParseError::TooLarge;
    res.detail = "token exceeds 16 KiB";
    return res;
  }
  Json root;
  Parser p(json);
  if (!p.parse(root, res.error, res.detail)) return res;
  if (root.type != Json::Type::Object) {
    res.error = ParseError::TypeMismatch;
    res.detail = "root must be object";
    return res;
  }
  if (root.object.size() != 2) {
    res.error = ParseError::UnknownField;
    res.detail = "envelope must contain exactly payload and signature";
    return res;
  }
  const Json* payload = find(root, "payload");
  const Json* sig = find(root, "signature");
  if (!payload || !sig) {
    res.error = ParseError::MissingField;
    res.detail = "missing payload or signature";
    return res;
  }
  if (payload->type != Json::Type::Object || sig->type != Json::Type::String) {
    res.error = ParseError::TypeMismatch;
    res.detail = "payload/signature type";
    return res;
  }

  static const char* allowed[] = {
      "version", "purpose", "machine", "os_build", "darwin",
      "kernel_build_sha256", "experiment_generation", "serial", "nonce",
      "issued_at", "not_before", "expires_at", "permissions"};
  if (payload->object.size() != sizeof(allowed) / sizeof(allowed[0])) {
    res.error = ParseError::UnknownField;
    res.detail = "payload field count mismatch";
    return res;
  }
  for (const auto& kv : payload->object) {
    bool known = false;
    for (const char* a : allowed)
      if (kv.first == a) { known = true; break; }
    if (!known) {
      res.error = ParseError::UnknownField;
      res.detail = "unknown payload field: " + kv.first;
      return res;
    }
  }
  auto get_str = [&](const char* key, std::string& dst) {
    const Json* v = find(*payload, key);
    if (!v) { res.error = ParseError::MissingField; res.detail = std::string("missing ") + key; return false; }
    if (v->type != Json::Type::String) { res.error = ParseError::TypeMismatch; res.detail = std::string("type ") + key; return false; }
    dst = v->string;
    return true;
  };
  auto get_int = [&](const char* key, uint64_t& dst) {
    const Json* v = find(*payload, key);
    if (!v) { res.error = ParseError::MissingField; res.detail = std::string("missing ") + key; return false; }
    if (v->type != Json::Type::Int) { res.error = ParseError::TypeMismatch; res.detail = std::string("type ") + key; return false; }
    dst = v->integer;
    return true;
  };

  Token t;
  if (!get_int("version", t.version) || !get_str("purpose", t.purpose) ||
      !get_str("machine", t.machine) || !get_str("os_build", t.os_build) ||
      !get_str("darwin", t.darwin) ||
      !get_str("kernel_build_sha256", t.kernel_build_sha256) ||
      !get_int("experiment_generation", t.experiment_generation) ||
      !get_int("serial", t.serial) || !get_str("nonce", t.nonce) ||
      !get_str("issued_at", t.issued_at) || !get_str("not_before", t.not_before) ||
      !get_str("expires_at", t.expires_at))
    return res;

  if (t.version != 1) { res.error = ParseError::InvalidValue; res.detail = "version"; return res; }
  if (t.purpose != "22G100_H4_MINIMAL_BRINGUP") {
    res.error = ParseError::InvalidValue;
    res.detail = "purpose";
    return res;
  }
  if (!all_hex_lower64(t.kernel_build_sha256)) {
    res.error = ParseError::InvalidValue;
    res.detail = "kernel_build_sha256 must be lowercase 64-hex";
    return res;
  }
  if (t.experiment_generation == 0 || t.serial == 0) {
    res.error = ParseError::InvalidValue;
    res.detail = "generation/serial must be >= 1";
    return res;
  }
  if (!valid_nonce(t.nonce)) {
    res.error = ParseError::InvalidValue;
    res.detail = "nonce format";
    return res;
  }
  if (!parse_iso8601_utc(t.issued_at, t.issued_epoch) ||
      !parse_iso8601_utc(t.not_before, t.not_before_epoch) ||
      !parse_iso8601_utc(t.expires_at, t.expires_epoch)) {
    res.error = ParseError::InvalidValue;
    res.detail = "timestamp format";
    return res;
  }
  if (t.issued_epoch > t.not_before_epoch || t.not_before_epoch >= t.expires_epoch) {
    res.error = ParseError::InvalidValue;
    res.detail = "timestamp ordering";
    return res;
  }

  const Json* perms = find(*payload, "permissions");
  if (!perms) { res.error = ParseError::MissingField; res.detail = "missing permissions"; return res; }
  if (perms->type != Json::Type::Array) { res.error = ParseError::TypeMismatch; res.detail = "permissions type"; return res; }
  static const char* allowed_perms[3] = {"H4_BRINGUP", "HCI_RESET_ONLY", "RECORD_LOGS"};
  if (perms->array.size() != 3) {
    res.error = ParseError::InvalidValue;
    res.detail = "permissions must be exact minimal set";
    return res;
  }
  for (const Json& pv : perms->array) {
    if (pv.type != Json::Type::String) {
      res.error = ParseError::TypeMismatch;
      res.detail = "permission element type";
      return res;
    }
    bool ok = false;
    for (const char* a : allowed_perms)
      if (pv.string == a) { ok = true; break; }
    if (!ok) {
      res.error = ParseError::InvalidValue;
      res.detail = "unknown or escalated permission: " + pv.string;
      return res;
    }
    if (std::find(t.permissions.begin(), t.permissions.end(), pv.string) != t.permissions.end()) {
      res.error = ParseError::InvalidValue;
      res.detail = "duplicate permission";
      return res;
    }
    t.permissions.push_back(pv.string);
  }
  std::sort(t.permissions.begin(), t.permissions.end());
  // Canonical permission order is the fixed minimal order, not lexicographic.
  t.permissions = {"H4_BRINGUP", "HCI_RESET_ONLY", "RECORD_LOGS"};

  if (!b64_decode_exact(sig->string, t.signature, 64)) {
    res.error = sig->string.size() % 4 == 0 ? ParseError::InvalidSignatureLength : ParseError::InvalidBase64;
    res.detail = "signature base64/length";
    return res;
  }
  t.signature_b64 = sig->string;

  // Canonical payload: fixed field order, compact UTF-8 JSON, fixed permissions.
  std::string cp = "{";
  cp += "\"version\":1";
  cp += ",\"purpose\":" + json_escape(t.purpose);
  cp += ",\"machine\":" + json_escape(t.machine);
  cp += ",\"os_build\":" + json_escape(t.os_build);
  cp += ",\"darwin\":" + json_escape(t.darwin);
  cp += ",\"kernel_build_sha256\":" + json_escape(t.kernel_build_sha256);
  cp += ",\"experiment_generation\":" + std::to_string(t.experiment_generation);
  cp += ",\"serial\":" + std::to_string(t.serial);
  cp += ",\"nonce\":" + json_escape(t.nonce);
  cp += ",\"issued_at\":" + json_escape(t.issued_at);
  cp += ",\"not_before\":" + json_escape(t.not_before);
  cp += ",\"expires_at\":" + json_escape(t.expires_at);
  cp += ",\"permissions\":[\"H4_BRINGUP\",\"HCI_RESET_ONLY\",\"RECORD_LOGS\"]}";
  t.canonical_payload = cp;

  res.ok = true;
  res.token = std::move(t);
  return res;
}

RevocationList parse_revocations(const std::string& json) {
  RevocationList r;
  Json root;
  Parser p(json);
  if (!p.parse(root, r.error, r.detail)) return r;
  if (root.type != Json::Type::Object) {
    r.error = ParseError::TypeMismatch;
    r.detail = "revocation root type";
    return r;
  }
  if (root.object.size() != 2 || !find(root, "revoked_serials") || !find(root, "all")) {
    r.error = ParseError::UnknownField;
    r.detail = "revocation fields";
    return r;
  }
  for (const auto& kv : root.object) {
    if (kv.first != "revoked_serials" && kv.first != "all") {
      r.error = ParseError::UnknownField;
      r.detail = "unknown revocation field";
      return r;
    }
  }
  const Json* all = find(root, "all");
  const Json* list = find(root, "revoked_serials");
  if (all->type != Json::Type::Bool || list->type != Json::Type::Array) {
    r.error = ParseError::TypeMismatch;
    r.detail = "revocation type";
    return r;
  }
  r.all = all->boolean;
  for (const Json& v : list->array) {
    if (v.type != Json::Type::Int || v.integer == 0) {
      r.error = ParseError::TypeMismatch;
      r.detail = "revoked serial must be positive integer";
      return r;
    }
    r.serials.push_back(v.integer);
  }
  r.ok = true;
  return r;
}

bool is_revoked(const RevocationList& list, uint64_t serial) {
  if (!list.ok) return false;
  if (list.all) return true;
  return std::find(list.serials.begin(), list.serials.end(), serial) != list.serials.end();
}

}  // namespace idroid::experimental::auth