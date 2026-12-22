// SPDX-License-Identifier: GPL-3.0-or-later
#include "runtime.hpp"

#include <cctype>
#include <ctime>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

#include "authorization.hpp"
#include "build_profile.hpp"
#include "manifest.hpp"
#include "owner_key.hpp"
#include "sha256.hpp"
#include "token.hpp"

namespace idroid::experimental::runtime {
namespace {

bool read_file(const std::string& path, std::string& out) {
  std::ifstream in(path, std::ios::binary);
  if (!in) return false;
  std::ostringstream ss;
  ss << in.rdbuf();
  out = ss.str();
  return true;
}

// Read key=value identity lines from the Guest root; this is the only source
// of Guest identity. Arguments/environment are never consulted.
void read_identity(const std::string& root, std::string& machine, std::string& build,
                   std::string& darwin) {
  machine.clear();
  build.clear();
  darwin.clear();
  std::string text;
  if (!read_file(root + "/System/Library/Caches/idroid/identity", text)) return;
  std::istringstream in(text);
  std::string line;
  while (std::getline(in, line)) {
    auto eq = line.find('=');
    if (eq == std::string::npos) continue;
    std::string k = line.substr(0, eq), v = line.substr(eq + 1);
    if (k == "machine") machine = v;
    else if (k == "os_build") build = v;
    else if (k == "os_release" || k == "darwin") darwin = v;
  }
  // fwprep writes Darwin as e.g. "24.6.0"; if only kern_version carries it,
  // no heuristic is applied: missing exact value stays UnknownBuild (fail closed).
}

uint64_t read_generation(const std::string& home) {
  std::string text;
  if (!read_file(home + "/experiment-state.json", text)) return 0;
  auto key = text.find("\"experiment_generation\"");
  if (key == std::string::npos) return 0;
  auto colon = text.find(':', key);
  if (colon == std::string::npos) return 0;
  size_t i = colon + 1;
  while (i < text.size() && std::isspace(static_cast<unsigned char>(text[i]))) ++i;
  if (i >= text.size() || !std::isdigit(static_cast<unsigned char>(text[i]))) return 0;
  uint64_t v = 0;
  while (i < text.size() && std::isdigit(static_cast<unsigned char>(text[i]))) {
    v = v * 10 + static_cast<uint64_t>(text[i++] - '0');
  }
  return v;
}

std::string identity_name(h4::BuildIdentity id) {
  switch (id) {
    case h4::BuildIdentity::Experimental22G100: return "Experimental22G100";
    case h4::BuildIdentity::Production22G100: return "Production22G100";
    case h4::BuildIdentity::Production24B156: return "Production24B156";
    default: return "UnknownBuild";
  }
}

}  // namespace

BootEvaluation evaluate_boot(const std::string& home_dir, const std::string& root_dir,
                             const std::string& self_exe_path) {
  BootEvaluation out;
  std::string machine, build, darwin;
  read_identity(root_dir, machine, build, darwin);
  h4::BuildProfile profile = h4::select_profile(machine, build, darwin, true);
  out.profile_identity = identity_name(profile.identity);
  out.production_h4_allowed = h4::production_h4_allowed(profile);

  if (!profile.valid || profile.identity != h4::BuildIdentity::Experimental22G100) {
    out.reason = "experimental_profile_required";
    out.token_status = auth::auth_status_name(auth::AuthStatus::ExperimentalProfileRequired);
    return out;
  }

  std::string manifest_json, manifest_parse_error;
  if (!read_file(home_dir + "/kernel-manifest-exp.json", manifest_json)) {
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

  std::string self_hash;
  if (!crypto::sha256_file_hex(self_exe_path, self_hash)) {
    out.manifest_status = "self_hash_unreadable";
    out.reason = "self_hash_unreadable";
    out.token_status = "not_evaluated";
    return out;
  }
  out.kernel_hash_match = (self_hash == mr.manifest.kernel_sha256);
  if (!manifest::verify_kernel_manifest(mr.manifest, self_hash)) {
    out.manifest_status = out.kernel_hash_match ? "manifest_binding_invalid" : "kernel_hash_mismatch";
    out.reason = out.manifest_status;
    out.token_status = "not_evaluated";
    return out;
  }
  out.manifest_valid = true;
  out.manifest_status = "verified";

  auth::AuthExpectations ex;
  ex.machine = machine;
  ex.os_build = build;
  ex.darwin = darwin;
  ex.kernel_build_sha256 = self_hash;
  ex.experiment_generation = read_generation(home_dir);
  ex.now_epoch = static_cast<int64_t>(std::time(nullptr));
  ex.owner_key_configured = owner_key::kConfigured;
  for (int i = 0; i < 32; ++i) ex.owner_public_key[i] = owner_key::kPublicKey[i];

  std::string token_json;
  if (read_file(home_dir + "/experiment-auth.json", token_json)) {
    ex.token_present = true;
    ex.token_json = token_json;
  }
  std::string revoked_json;
  if (read_file(home_dir + "/experiment-auth-revoked.json", revoked_json)) {
    ex.revocation_present = true;
    ex.revocations = auth::parse_revocations(revoked_json);
  }

  auth::ExperimentalGate gate;
  auth::AuthEvaluation eval = gate.evaluate(ex, profile);
  out.runtime_authorization = gate.runtime_authorization();
  out.experimental_h4_allowed = gate.experimental_h4_allowed();
  out.token_status = auth::auth_status_name(eval.status);
  out.reason = out.runtime_authorization ? eval.detail : std::string("fail_closed:") + out.token_status;
  out.production_h4_allowed = gate.production_h4_allowed();
  return out;
}

}  // namespace idroid::experimental::runtime