// SPDX-License-Identifier: GPL-3.0-or-later
#include "manifest.hpp"

#include <cctype>
#include <map>
#include <vector>

namespace idroid::experimental::manifest {
namespace {

bool is_hex64(const std::string& s) {
  if (s.size() != 64) return false;
  for (char c : s)
    if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
  return true;
}

struct Val {
  bool is_bool = false;
  bool b = false;
  std::string s;
};

bool parse_top(const std::string& in, std::map<std::string, Val>& out, std::string& err) {
  size_t i = 0, n = in.size();
  auto ws = [&]() {
    while (i < n && (in[i] == ' ' || in[i] == '\n' || in[i] == '\r' || in[i] == '\t')) ++i;
  };
  auto str = [&](std::string& s) {
    if (i >= n || in[i] != '"') return false;
    ++i;
    s.clear();
    while (i < n && in[i] != '"') {
      if (in[i] == '\\' || static_cast<unsigned char>(in[i]) < 0x20) return false;
      s.push_back(in[i++]);
    }
    if (i >= n) return false;
    ++i;
    return true;
  };
  if (in.size() > 4096) { err = "manifest too large"; return false; }
  ws();
  if (i >= n || in[i] != '{') { err = "manifest must be object"; return false; }
  ++i;
  ws();
  if (i < n && in[i] == '}') { err = "empty manifest"; return false; }
  for (;;) {
    ws();
    std::string key;
    if (!str(key)) { err = "manifest key syntax"; return false; }
    if (out.count(key)) { err = "duplicate manifest key"; return false; }
    ws();
    if (i >= n || in[i] != ':') { err = "manifest expected ':'"; return false; }
    ++i;
    ws();
    Val v;
    if (i < n && in[i] == '"') {
      if (!str(v.s)) { err = "manifest string syntax"; return false; }
    } else if (in.compare(i, 4, "true") == 0) {
      v.is_bool = true; v.b = true; i += 4;
    } else if (in.compare(i, 5, "false") == 0) {
      v.is_bool = true; v.b = false; i += 5;
    } else {
      err = "manifest value type";
      return false;
    }
    out[key] = v;
    ws();
    if (i < n && in[i] == ',') { ++i; continue; }
    if (i < n && in[i] == '}') { ++i; break; }
    err = "manifest expected ',' or '}'";
    return false;
  }
  ws();
  if (i != n) { err = "trailing manifest content"; return false; }
  return true;
}

}  // namespace

ManifestParseResult parse_manifest(const std::string& json) {
  ManifestParseResult r;
  std::map<std::string, Val> vals;
  if (!parse_top(json, vals, r.detail)) return r;
  static const char* required[] = {
      "experimental", "target_machine", "target_os_build", "target_darwin",
      "kernel_sha256", "host_sha256", "production_h4_gate",
      "experimental_h4_default", "token_required"};
  if (vals.size() != sizeof(required) / sizeof(required[0])) {
    r.detail = "manifest field count mismatch or unknown field";
    return r;
  }
  for (const char* k : required)
    if (!vals.count(k)) { r.detail = std::string("missing manifest field: ") + k; return r; }
  for (const auto& kv : vals) {
    bool known = false;
    for (const char* k : required)
      if (kv.first == k) known = true;
    if (!known) { r.detail = "unknown manifest field: " + kv.first; return r; }
  }
  auto bool_field = [&](const char* k, bool& dst) {
    auto it = vals.find(k);
    if (it == vals.end() || !it->second.is_bool) return false;
    dst = it->second.b;
    return true;
  };
  auto str_field = [&](const char* k, std::string& dst) {
    auto it = vals.find(k);
    if (it == vals.end() || it->second.is_bool) return false;
    dst = it->second.s;
    return true;
  };
  BuildManifest m;
  if (!bool_field("experimental", m.experimental) ||
      !bool_field("production_h4_gate", m.production_h4_gate) ||
      !bool_field("experimental_h4_default", m.experimental_h4_default) ||
      !bool_field("token_required", m.token_required) ||
      !str_field("target_machine", m.target_machine) ||
      !str_field("target_os_build", m.target_os_build) ||
      !str_field("target_darwin", m.target_darwin) ||
      !str_field("kernel_sha256", m.kernel_sha256) ||
      !str_field("host_sha256", m.host_sha256)) {
    r.detail = "manifest field type mismatch";
    return r;
  }
  if (!is_hex64(m.kernel_sha256) || !is_hex64(m.host_sha256)) {
    r.detail = "manifest sha256 must be 64 lowercase hex";
    return r;
  }
  r.ok = true;
  r.manifest = m;
  return r;
}

bool verify_kernel_manifest(const BuildManifest& m, const std::string& actual_kernel_sha256) {
  return m.experimental && m.target_machine == "iPhone14,7" &&
         m.target_os_build == "22G100" && m.target_darwin == "24.6.0" &&
         !m.production_h4_gate && !m.experimental_h4_default && m.token_required &&
         m.kernel_sha256 == actual_kernel_sha256 && is_hex64(actual_kernel_sha256);
}

bool verify_manifest_binding(const BuildManifest& m, const std::string& actual_kernel_sha256,
                             const std::string& actual_host_sha256) {
  return verify_kernel_manifest(m, actual_kernel_sha256) &&
         m.host_sha256 == actual_host_sha256 && is_hex64(actual_host_sha256);
}

}  // namespace idroid::experimental::manifest