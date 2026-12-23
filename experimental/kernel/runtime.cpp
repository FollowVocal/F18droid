// SPDX-License-Identifier: GPL-3.0-or-later
#include "runtime.hpp"

#include <algorithm>
#include <cctype>
#include <ctime>
#include <fstream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

#include "authorization.hpp"
#include "build_profile.hpp"
#include "manifest.hpp"
#include "nonce_store.hpp"
#include "owner_key.hpp"
#include "sha256.hpp"
#include "token.hpp"

namespace idroid::experimental::runtime {
namespace {

bool read_file_limit(const std::string& path, std::string& out, size_t limit) {
  std::ifstream in(path, std::ios::binary);
  if (!in) return false;
  out.clear();
  char buf[4096];
  while (in) {
    in.read(buf, sizeof buf);
    std::streamsize n = in.gcount();
    if (n <= 0) break;
    if (out.size() + static_cast<size_t>(n) > limit) return false;
    out.append(buf, static_cast<size_t>(n));
  }
  return true;
}

std::string trim(std::string s) {
  size_t a = 0, b = s.size();
  while (a < b && std::isspace(static_cast<unsigned char>(s[a]))) ++a;
  while (b > a && std::isspace(static_cast<unsigned char>(s[b - 1]))) --b;
  return s.substr(a, b - a);
}

std::string plist_value(const std::string& xml, const std::string& key) {
  std::string k = "<key>" + key + "</key>";
  auto at = xml.find(k);
  if (at == std::string::npos) return "";
  auto s = xml.find("<string>", at + k.size());
  if (s == std::string::npos) return "";
  auto e = xml.find("</string>", s + 8);
  if (e == std::string::npos) return "";
  return trim(xml.substr(s + 8, e - (s + 8)));
}

std::string identity_name(h4::BuildIdentity id) {
  switch (id) {
    case h4::BuildIdentity::Experimental22G100: return "Experimental22G100";
    case h4::BuildIdentity::Production22G100: return "Production22G100";
    case h4::BuildIdentity::Production24B156: return "Production24B156";
    default: return "UnknownBuild";
  }
}

bool json_read_string(const std::string& s, size_t& i, std::string& out) {
  if (i >= s.size() || s[i] != '"') return false;
  ++i;
  out.clear();
  while (i < s.size()) {
    char c = s[i++];
    if (c == '"') return true;
    if (c == '\\' || static_cast<unsigned char>(c) < 0x20) return false;
    out.push_back(c);
  }
  return false;
}

bool json_read_uint(const std::string& s, size_t& i, uint64_t& out) {
  if (i >= s.size() || !std::isdigit(static_cast<unsigned char>(s[i]))) return false;
  uint64_t v = 0;
  while (i < s.size() && std::isdigit(static_cast<unsigned char>(s[i]))) {
    uint64_t d = static_cast<uint64_t>(s[i++] - '0');
    if (v > (UINT64_MAX - d) / 10) return false;
    v = v * 10 + d;
  }
  out = v;
  return true;
}

// Strict parser for {"experiment_generation":N,"high_water":N}.
uint64_t parse_generation_text(const std::string& input) {
  std::string s = trim(input);
  size_t i = 0;
  if (s.empty() || s[0] != '{') return 0;
  ++i;
  std::map<std::string, uint64_t> fields;
  while (i < s.size()) {
    while (i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) ++i;
    if (i < s.size() && s[i] == '}') { ++i; break; }
    std::string key;
    if (!json_read_string(s, i, key)) return 0;
    while (i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) ++i;
    if (i >= s.size() || s[i] != ':') return 0;
    ++i;
    while (i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) ++i;
    uint64_t v = 0;
    if (!json_read_uint(s, i, v)) return 0;
    if (key != "experiment_generation" && key != "high_water") return 0;
    if (fields.count(key)) return 0;
    fields[key] = v;
    while (i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) ++i;
    if (i < s.size() && s[i] == ',') { ++i; continue; }
    if (i < s.size() && s[i] == '}') { ++i; break; }
    return 0;
  }
  while (i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) ++i;
  if (i != s.size() || fields.size() != 2) return 0;
  uint64_t g = fields["experiment_generation"];
  uint64_t h = fields["high_water"];
  if (g == 0 || g != h) return 0;
  return g;
}

#ifdef IDROID_EXPERIMENTAL_TEST
bool g_test_owner_configured = false;
uint8_t g_test_owner_key[32] = {0};
#endif

}  // namespace

GuestIdentity parse_guest_identity(const std::string& root_dir) {
  GuestIdentity out;
  std::string text;
  if (!read_file_limit(root_dir + "/System/Library/Caches/idroid/identity", text, 4096)) {
    out.status = "identity_unreadable";
    return out;
  }
  std::map<std::string, std::string> kv;
  std::istringstream in(text);
  std::string line;
  while (std::getline(in, line)) {
    line = trim(line);
    if (line.empty()) continue;
    auto eq = line.find('=');
    if (eq == std::string::npos || eq == 0 || eq + 1 >= line.size()) {
      out.status = "identity_malformed";
      return out;
    }
    std::string k = trim(line.substr(0, eq));
    std::string v = trim(line.substr(eq + 1));
    if (v.empty() || kv.count(k)) { out.status = "identity_malformed"; return out; }
    if (k != "machine" && k != "os_version" && k != "os_build" && k != "os_release" &&
        k != "kern_version" && k != "board") {
      out.status = "identity_unknown_field";
      return out;
    }
    kv[k] = v;
  }
  if (!kv.count("os_version") || !kv.count("os_build") || !kv.count("os_release") ||
      !kv.count("kern_version")) {
    out.status = "identity_missing_field";
    return out;
  }
  out.machine = kv.count("machine") ? kv["machine"] : "iPhone14,7";
  out.version = kv["os_version"];
  out.build = kv["os_build"];
  out.darwin = kv["os_release"];
  out.board = kv.count("board") ? kv["board"] : "";
  if (out.machine != "iPhone14,7") { out.status = "machine_mismatch"; return out; }
  if (out.version != "18.6.2") { out.status = "product_version_mismatch"; return out; }
  if (out.build != "22G100") { out.status = "build_mismatch"; return out; }
  if (out.darwin != "24.6.0") { out.status = "darwin_mismatch"; return out; }
  if (kv["kern_version"].rfind("Darwin Kernel Version 24.6.0", 0) != 0) {
    out.status = "kern_version_mismatch";
    return out;
  }
  if (!out.board.empty() && out.board != "D27AP") {
    out.status = "board_mismatch";
    return out;
  }

  // Cross-check SystemVersion.plist (must exist and agree).
  std::string plist;
  if (!read_file_limit(root_dir + "/System/Library/CoreServices/SystemVersion.plist",
                       plist, 16384)) {
    out.status = "system_version_unreadable";
    return out;
  }
  if (plist_value(plist, "ProductVersion") != "18.6.2" ||
      plist_value(plist, "ProductBuildVersion") != "22G100") {
    out.status = "system_version_mismatch";
    return out;
  }

  // DeviceTree/board cross-check when the tree is available.
  const std::string dt_path = root_dir + "/System/Library/Caches/idroid/DeviceTree";
  std::ifstream dt(dt_path, std::ios::binary);
  if (dt) {
    std::string raw;
    char buf[4096];
    size_t total = 0;
    while (dt && total < (1u << 20)) {
      dt.read(buf, sizeof buf);
      std::streamsize n = dt.gcount();
      if (n <= 0) break;
      if (total + static_cast<size_t>(n) > (1u << 20))
        n = static_cast<std::streamsize>((1u << 20) - total);
      raw.append(buf, static_cast<size_t>(n));
      total += static_cast<size_t>(n);
    }
    std::string lower = raw;
    std::transform(lower.begin(), lower.end(), lower.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    if (raw.find("D27AP") == std::string::npos &&
        lower.find("d27ap") == std::string::npos &&
        raw.find("iPhone14,7") == std::string::npos) {
      out.status = "device_tree_mismatch";
      return out;
    }
    out.board = "D27AP";
  } else if (out.board.empty()) {
    out.board = "unavailable";
  }

  out.valid = true;
  out.status = "verified";
  return out;
}

uint64_t read_generation_state(const std::string& home_dir) {
  std::string text;
  if (!read_file_limit(home_dir + "/experiment-state.json", text, 4096)) return 0;
  return parse_generation_text(text);
}

#ifdef IDROID_EXPERIMENTAL_TEST
void set_test_owner_key(const uint8_t key[32], bool configured) {
  g_test_owner_configured = configured;
  for (int i = 0; i < 32; ++i) g_test_owner_key[i] = key ? key[i] : 0;
}
void reset_test_owner_key() {
  g_test_owner_configured = false;
  for (int i = 0; i < 32; ++i) g_test_owner_key[i] = 0;
}
#endif

BootEvaluation evaluate_boot(const std::string& home_dir, const std::string& root_dir,
                             const std::string& self_exe_path,
                             const std::string& host_apk_path) {
  BootEvaluation out;
  GuestIdentity gi = parse_guest_identity(root_dir);
  out.guest_identity_valid = gi.valid;
  out.guest_identity_status = gi.status;
  h4::BuildProfile profile = h4::select_profile(gi.machine, gi.build, gi.darwin, true);
  out.profile_identity = identity_name(profile.identity);
  out.production_h4_allowed = h4::production_h4_allowed(profile);
  if (!gi.valid) {
    out.reason = "guest_identity:" + gi.status;
    out.token_status = "not_evaluated";
    return out;
  }
  if (!profile.valid || profile.identity != h4::BuildIdentity::Experimental22G100) {
    out.reason = "experimental_profile_required";
    out.token_status = auth::auth_status_name(auth::AuthStatus::ExperimentalProfileRequired);
    return out;
  }

  std::string manifest_json;
  if (!read_file_limit(home_dir + "/kernel-manifest-exp.json", manifest_json, 16384)) {
    out.manifest_status = "missing_kernel_manifest";
    out.reason = "manifest_missing";
    out.token_status = "not_evaluated";
    return out;
  }
  auto mr = manifest::parse_manifest(manifest_json);
  if (!mr.ok) {
    out.manifest_status = "malformed_kernel_manifest: " + mr.detail;
    out.reason = "manifest_invalid";
    out.token_status = "not_evaluated";
    return out;
  }
  std::string self_hash, host_hash;
  if (!crypto::sha256_file_hex(self_exe_path, self_hash)) {
    out.manifest_status = "self_hash_unreadable";
    out.reason = "self_hash_unreadable";
    out.token_status = "not_evaluated";
    return out;
  }
  if (host_apk_path.empty() || !crypto::sha256_file_hex(host_apk_path, host_hash)) {
    out.manifest_status = "host_hash_unreadable";
    out.reason = "host_hash_unreadable";
    out.token_status = "not_evaluated";
    return out;
  }
  out.kernel_hash_match = (self_hash == mr.manifest.kernel_sha256);
  out.host_hash_match = (host_hash == mr.manifest.host_sha256);
  if (!out.kernel_hash_match) {
    out.manifest_status = "kernel_hash_mismatch";
    out.reason = "kernel_hash_mismatch";
    out.token_status = "not_evaluated";
    return out;
  }
  if (!out.host_hash_match) {
    out.manifest_status = "host_hash_mismatch";
    out.reason = "host_hash_mismatch";
    out.token_status = "not_evaluated";
    return out;
  }
  if (!manifest::verify_manifest_binding(mr.manifest, self_hash, host_hash)) {
    out.manifest_status = "manifest_binding_invalid";
    out.reason = "manifest_binding_invalid";
    out.token_status = "not_evaluated";
    return out;
  }
  out.manifest_valid = true;
  out.manifest_status = "verified";

  out.generation = read_generation_state(home_dir);
  out.generation_valid = out.generation > 0;
  if (!out.generation_valid) {
    out.reason = "generation_state_missing_or_corrupt";
    out.token_status = "not_evaluated";
    return out;
  }

  // Kernel identity/Manifest/Generation/Identity all validated. Guest may boot
  // in restricted mode; H4 authorization is a separate, later state.
  out.kernel_validated = true;
  out.guest_boot_allowed = true;
  out.runtime_authorization = true;
  out.state = "GUEST_BOOT_ALLOWED";
  out.reason = "kernel_validated_guest_boot_allowed_h4_not_authorized";
  out.token_status = "missing_token";

  auth::AuthExpectations ex;
  ex.machine = gi.machine;
  ex.os_build = gi.build;
  ex.darwin = gi.darwin;
  ex.kernel_build_sha256 = self_hash;
  ex.experiment_generation = out.generation;
  ex.now_epoch = static_cast<int64_t>(std::time(nullptr));
  ex.owner_key_configured = owner_key::kConfigured;
  for (int i = 0; i < 32; ++i) ex.owner_public_key[i] = owner_key::kPublicKey[i];
#ifdef IDROID_EXPERIMENTAL_TEST
  if (g_test_owner_configured) {
    ex.owner_key_configured = true;
    for (int i = 0; i < 32; ++i) ex.owner_public_key[i] = g_test_owner_key[i];
  }
#endif

  std::string token_json;
  if (read_file_limit(home_dir + "/experiment-auth.json", token_json, 16384)) {
    ex.token_present = true;
    ex.token_json = token_json;
  }
  std::string revoked_json;
  if (read_file_limit(home_dir + "/experiment-auth-revoked.json", revoked_json, 65536)) {
    ex.revocation_present = true;
    ex.revocations = auth::parse_revocations(revoked_json);
  }

  auth::ExperimentalGate gate;
  auth::AuthEvaluation eval = gate.evaluate(ex, profile);
  if (!eval.authorized) {
    out.experimental_h4_allowed = false;
    out.transport_enabled = false;
    out.token_status = auth::auth_status_name(eval.status);
    out.reason = "restricted_guest_only_h4_denied:" + out.token_status;
    return out;
  }

  // Host must have reserved this nonce in the shared persistent used-nonce file.
  // Kernel consumes it only after all token checks pass; replay/corruption closes H4.
  std::string nonce_status;
  const std::string nonce_path = home_dir + "/experiment-used-nonces.tsv";
  if (!consume_reserved_nonce(nonce_path, eval.nonce, out.generation, self_hash, nonce_status)) {
    out.experimental_h4_allowed = false;
    out.transport_enabled = false;
    out.token_status = "nonce_rejected:" + nonce_status;
    out.reason = "restricted_guest_only_h4_denied:" + nonce_status;
    gate.close(auth::AuthStatus::ReplayDetected);
    return out;
  }

  out.experimental_h4_allowed = true;
  out.transport_enabled = false;  // Transport remains default closed; never auto-upgraded.
  out.state = "EXPERIMENTAL_H4_AUTHORIZED";
  out.token_status = "authorized_nonce_consumed";
  out.reason = "experimental_h4_authorized_transport_disabled";
  return out;
}

BootEvaluation evaluate_boot(const std::string& home_dir, const std::string& root_dir,
                             const std::string& self_exe_path) {
  return evaluate_boot(home_dir, root_dir, self_exe_path, "");
}

}  // namespace idroid::experimental::runtime