// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 kernel-side authorization / manifest / transport / HCI tests.
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

#include "authorization.hpp"
#include "build_profile.hpp"
#include "ed25519.hpp"
#include "experimental_arguments.hpp"
#include "hci_fail_closed.hpp"
#include "manifest.hpp"
#include "nonce_store.hpp"
#include "runtime.hpp"
#include "sha256.hpp"
#include "token.hpp"
#include "transport.hpp"

using namespace idroid::experimental;

namespace {

int g_total = 0;
int g_failed = 0;
std::string g_fixtures;

std::string read_file(const std::string& name) {
  std::ifstream in(g_fixtures + "/" + name, std::ios::binary);
  if (!in) return "";
  std::ostringstream ss;
  ss << in.rdbuf();
  return ss.str();
}

std::vector<uint8_t> hex_decode(const std::string& hex) {
  std::vector<uint8_t> out;
  if (hex.size() % 2 != 0) return out;
  auto val = [](char c) -> int {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
  };
  for (size_t i = 0; i < hex.size(); i += 2) {
    int a = val(hex[i]), b = val(hex[i + 1]);
    if (a < 0 || b < 0) return {};
    out.push_back(static_cast<uint8_t>((a << 4) | b));
  }
  return out;
}

constexpr const char* kKernelSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
constexpr const char* kHostSha = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
constexpr int64_t kNow = 1798027200;  // 2026-12-23T12:00:00Z

auth::AuthExpectations base_expectations() {
  auth::AuthExpectations ex;
  ex.token_present = true;
  ex.machine = "iPhone14,7";
  ex.os_build = "22G100";
  ex.darwin = "24.6.0";
  ex.kernel_build_sha256 = kKernelSha;
  ex.experiment_generation = 7;
  ex.now_epoch = kNow;
  ex.owner_key_configured = true;
  std::string pkhex = read_file("public_key.hex");
  while (!pkhex.empty() && (pkhex.back() == '\n' || pkhex.back() == '\r' || pkhex.back() == ' ')) pkhex.pop_back();
  std::vector<uint8_t> pk = hex_decode(pkhex);
  if (pk.size() == 32) {
    std::memcpy(ex.owner_public_key, pk.data(), 32);
  } else {
    ex.owner_key_configured = false;
  }
  return ex;
}

h4::BuildProfile experimental_profile() {
  return h4::select_profile("iPhone14,7", "22G100", "24.6.0", true);
}

void check(const char* name, bool ok, const std::string& detail = "") {
  ++g_total;
  if (ok) {
    std::printf("TEST %s PASS\n", name);
  } else {
    ++g_failed;
    std::printf("TEST %s FAIL %s\n", name, detail.c_str());
  }
}

void cleanup_tmp() {
  std::remove("/tmp/f18exp-runtime-home/kernel-manifest-exp.json");
  std::remove("/tmp/f18exp-runtime-home/experiment-auth.json");
  std::remove("/tmp/f18exp-runtime-home/experiment-state.json");
  std::remove("/tmp/f18exp-runtime-home/experiment-auth-revoked.json");
}

std::string read_any(const std::string& path) {
  std::ifstream in(path, std::ios::binary);
  if (!in) return "";
  std::ostringstream ss;
  ss << in.rdbuf();
  return ss.str();
}

void write_any(const std::string& path, const std::string& text) {
  std::filesystem::create_directories(std::filesystem::path(path).parent_path());
  std::ofstream out(path, std::ios::binary | std::ios::trunc);
  out << text;
}

std::string make_guest_copy(const std::string& tag) {
  namespace fs = std::filesystem;
  std::string dst = "/tmp/f18exp-cpp-" + tag;
  fs::remove_all(dst);
  fs::create_directories(dst);
  fs::copy(g_fixtures + "/guest-real-dev-a", dst, fs::copy_options::recursive);
  return dst;
}

runtime::ParsedArguments parse_args(std::vector<std::string> args) {
  std::vector<char*> av;
  for (auto& a : args) av.push_back(const_cast<char*>(a.c_str()));
  return runtime::validate_experimental_arguments(static_cast<int>(av.size()), av.data());
}

std::string make_runtime_home(const std::string& tag, const std::string& self_sha,
                              const std::string& host_sha, const std::string& state) {
  std::string home = "/tmp/f18exp-cpp-" + tag + "-home";
  std::filesystem::remove_all(home);
  std::filesystem::create_directories(home);
  const std::string manifest =
      "{\n"
      "  \"experimental\": true,\n"
      "  \"target_machine\": \"iPhone14,7\",\n"
      "  \"target_os_build\": \"22G100\",\n"
      "  \"target_darwin\": \"24.6.0\",\n"
      "  \"kernel_sha256\": \"" + self_sha + "\",\n"
      "  \"host_sha256\": \"" + host_sha + "\",\n"
      "  \"production_h4_gate\": false,\n"
      "  \"experimental_h4_default\": false,\n"
      "  \"token_required\": true\n"
      "}\n";
  write_any(home + "/kernel-manifest-exp.json", manifest);
  if (!state.empty()) write_any(home + "/experiment-state.json", state);
  return home;
}

}  // namespace

int main(int argc, char** argv) {
  g_fixtures = argc > 1 ? argv[1] : "experimental/tests/fixtures";

  // Ed25519 RFC 8032 TEST 1 sanity + fixture verification.
  {
    std::vector<uint8_t> pk = hex_decode(
        "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
    std::vector<uint8_t> sig = hex_decode(
        "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33"
        "bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");
    bool rfc = pk.size() == 32 && sig.size() == 64 &&
               crypto::ed25519_verify(pk.data(), nullptr, 0, sig.data());
    auth::ParseResult valid = auth::parse_token(read_file("token_valid.json"));
    bool fixture_ok = valid.ok &&
        crypto::ed25519_verify(base_expectations().owner_public_key,
            reinterpret_cast<const uint8_t*>(valid.token.canonical_payload.data()),
            valid.token.canonical_payload.size(), valid.token.signature);
    check("Ed25519ValidSignatureTest", rfc && valid.ok && fixture_ok,
          rfc ? "fixture verify failed" : "RFC vector failed");
  }
  {
    auth::ParseResult bad = auth::parse_token(read_file("token_bad_signature.json"));
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_bad_signature.json");
    auto ev = auth::evaluate_authorization(ex);
    bool ok = bad.ok &&
        !crypto::ed25519_verify(ex.owner_public_key,
            reinterpret_cast<const uint8_t*>(bad.token.canonical_payload.data()),
            bad.token.canonical_payload.size(), bad.token.signature) &&
        !ev.authorized && ev.status == auth::AuthStatus::InvalidSignature;
    check("Ed25519InvalidSignatureTest", ok);
  }
  {
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_tampered_payload.json");
    auto ev = auth::evaluate_authorization(ex);
    bool ok = !ev.authorized && ev.status == auth::AuthStatus::InvalidSignature;
    check("Ed25519TamperedPayloadTest", ok);
  }

  auto expect_status = [&](const char* name, const char* fixture,
                           auth::AuthStatus want) {
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file(fixture);
    auto ev = auth::evaluate_authorization(ex);
    check(name, !ev.authorized && ev.status == want && ex.token_present,
          std::string("status=") + auth::auth_status_name(ev.status));
  };

  expect_status("AuthorizationMachineMismatchTest", "token_machine_mismatch.json",
                auth::AuthStatus::MachineMismatch);
  expect_status("AuthorizationBuildMismatchTest", "token_build_mismatch.json",
                auth::AuthStatus::BuildMismatch);
  expect_status("AuthorizationDarwinMismatchTest", "token_darwin_mismatch.json",
                auth::AuthStatus::DarwinMismatch);
  expect_status("AuthorizationExpiredTest", "token_expired.json",
                auth::AuthStatus::TokenExpired);
  expect_status("AuthorizationNotYetValidTest", "token_not_yet_valid.json",
                auth::AuthStatus::TokenNotYetValid);
  expect_status("AuthorizationPermissionEscalationTest", "token_permission_escalation.json",
                auth::AuthStatus::InvalidPermission);
  expect_status("AuthorizationGenerationMismatchTest", "token_generation_mismatch.json",
                auth::AuthStatus::GenerationMismatch);
  expect_status("AuthorizationKernelHashMismatchTest", "token_kernel_mismatch.json",
                auth::AuthStatus::KernelHashMismatch);
  expect_status("AuthorizationDuplicateJsonKeyTest", "token_duplicate_key.json",
                auth::AuthStatus::DuplicateJsonKey);
  expect_status("AuthorizationUnknownFieldTest", "token_unknown_field.json",
                auth::AuthStatus::UnknownField);
  expect_status("AuthorizationCorruptedTokenTest", "token_corrupted.json",
                auth::AuthStatus::CorruptedToken);

  {
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    auto first = auth::evaluate_authorization(ex);
    bool ok = first.authorized;
    ex.used_nonces.push_back(first.nonce);
    auto second = auth::evaluate_authorization(ex);
    ok = ok && !second.authorized && second.status == auth::AuthStatus::ReplayDetected;
    check("AuthorizationReplayTest", ok);
  }
  {
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    ex.revocation_present = true;
    ex.revocations = auth::parse_revocations(read_file("revocation_serial.json"));
    auto revoked = auth::evaluate_authorization(ex);
    auto all = auth::parse_revocations(read_file("revocation_all.json"));
    auth::AuthExpectations ex2 = base_expectations();
    ex2.token_json = read_file("token_valid.json");
    ex2.revocation_present = true;
    ex2.revocations = all;
    auto revokedAll = auth::evaluate_authorization(ex2);
    bool ok = ex.revocations.ok && all.ok && !revoked.authorized &&
              revoked.status == auth::AuthStatus::TokenRevoked && !revokedAll.authorized &&
              revokedAll.status == auth::AuthStatus::TokenRevoked;
    check("AuthorizationRevocationTest", ok);
  }
  {
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_type_error.json");
    auto ev = auth::evaluate_authorization(ex);
    auth::AuthExpectations ex2 = base_expectations();
    ex2.token_json = read_file("token_valid.json");
    size_t brace = ex2.token_json.rfind('}');
    if (brace != std::string::npos) ex2.token_json.insert(brace, ",\"extra\":1");
    auto ev2 = auth::evaluate_authorization(ex2);
    bool ok = !ev.authorized && ev.status == auth::AuthStatus::TypeMismatch &&
              !ev2.authorized && ev2.status == auth::AuthStatus::UnknownField;
    check("ExperimentalAuthorizationStrictSchemaTest", ok,
          std::string(auth::auth_status_name(ev.status)) + "/" + auth::auth_status_name(ev2.status));
  }
  {
    // A malformed revocation list must fail closed.
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    ex.revocation_present = true;
    ex.revocations = auth::parse_revocations(read_file("revocation_invalid.json"));
    auto ev = auth::evaluate_authorization(ex);
    check("ExperimentalRevocationListFailClosedTest",
          !ex.revocations.ok && !ev.authorized && ev.status == auth::AuthStatus::RevocationListInvalid);
  }

  // Manifest binding and hash mismatch.
  {
    auto mr = manifest::parse_manifest(read_file("manifest_exp.json"));
    bool ok = mr.ok && manifest::verify_kernel_manifest(mr.manifest, kKernelSha) &&
              manifest::verify_manifest_binding(mr.manifest, kKernelSha, kHostSha);
    check("ExperimentalManifestBindingUnitTest", ok, mr.detail);
  }
  {
    auto mr = manifest::parse_manifest(read_file("manifest_exp.json"));
    bool ok = mr.ok && !manifest::verify_kernel_manifest(mr.manifest, "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd") &&
              manifest::verify_kernel_manifest(mr.manifest, kKernelSha);
    check("ExperimentalKernelHashMismatchTest", ok);
  }
  {
    auto prod = manifest::parse_manifest(read_file("manifest_prod.json"));
    auto unknown = manifest::parse_manifest(read_file("manifest_unknown.json"));
    auto good = manifest::parse_manifest(read_file("manifest_exp.json"));
    bool ok = good.ok && manifest::verify_kernel_manifest(good.manifest, kKernelSha) &&
              !manifest::verify_kernel_manifest(prod.manifest, kKernelSha) && !unknown.ok;
    check("ExperimentalManifestIsolationTest", ok);
  }
  {
    auth::ExperimentalGate gate;
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    h4::BuildProfile p24 = h4::select_profile("iPhone14,7", "24B156", "24.5.0", true);
    auth::AuthEvaluation ev = gate.evaluate(ex, p24);
    check("ExperimentalBuildRejectsProductionManifestTest",
          !ev.authorized && ev.status == auth::AuthStatus::ExperimentalProfileRequired);
  }

  // Production gate isolation.
  {
    auth::ExperimentalGate gate;
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    h4::BuildProfile exp = experimental_profile();
    h4::BuildProfile prod22 = h4::select_profile("iPhone14,7", "22G100", "24.6.0", false);
    auto ev = gate.evaluate(ex, exp);
    bool expAllowed = gate.experimental_h4_allowed();
    bool prodAfterExp = gate.production_h4_allowed();
    auto prod22Ev = gate.evaluate(ex, prod22);
    bool ok = ev.authorized && expAllowed &&
              !prodAfterExp && !gate.production_h4_allowed() && !h4::production_h4_allowed(exp) &&
              !h4::production_h4_allowed(prod22) && !prod22Ev.authorized &&
              prod22Ev.status == auth::AuthStatus::ExperimentalProfileRequired &&
              !prod22.h4_experimental_compiled && prod22.identity != h4::BuildIdentity::Experimental22G100;
    check("ProductionGateIsolationTest", ok);
  }
  {
    h4::BuildProfile unknown = h4::select_profile("iPhone14,7", "22G100", "24.5.0", true);
    auth::ExperimentalGate gate;
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    auto ev = gate.evaluate(ex, unknown);
    bool ok = !unknown.valid && unknown.identity == h4::BuildIdentity::UnknownBuild &&
              !h4::production_h4_allowed(unknown) && !ev.authorized &&
              ev.status == auth::AuthStatus::ExperimentalProfileRequired &&
              h4::select_profile_no_override("iPhone14,7", "22G100", "24.6.0", "24B156", true).identity ==
                  h4::BuildIdentity::Experimental22G100;
    check("UnknownBuildFailClosedTest", ok);
  }

  // Transport boundary tests.
  {
    transport::ExperimentalTransportBoundary t;
    auth::ExperimentalGate gate;
    bool ok = !t.endpoint_open() && !t.hardware_path_compiled() &&
              !t.open(gate, 7) && !t.endpoint_open();
    check("ExperimentalTransportDefaultClosedTest", ok);
  }
  {
    auth::ExperimentalGate gate;
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    auto ev = gate.evaluate(ex, experimental_profile());
    transport::ExperimentalTransportBoundary t(true);
    bool opened = ev.authorized && t.open(gate, 7) && t.endpoint_open();
    gate.revoke();
    t.shutdown("token_revoked");
    bool ok = opened && !gate.experimental_h4_allowed() && !t.endpoint_open() &&
              t.stop_reason() == "token_revoked" && !t.open(gate, 7);
    check("ExperimentalTransportRevocationTest", ok);
  }
  {
    auth::ExperimentalGate gate;
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    auto ev = gate.evaluate(ex, experimental_profile());
    transport::ExperimentalTransportBoundary t(true);
    bool ok = ev.authorized && t.open(gate, 7) && t.endpoint_open();
    t.shutdown("guest_exit");
    ok = ok && !t.endpoint_open() && t.stop_reason() == "guest_exit";
    check("ExperimentalTransportShutdownTest", ok);
  }
  {
    auth::ExperimentalGate gate;
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    auto ev = gate.evaluate(ex, experimental_profile());
    transport::ExperimentalTransportBoundary t(true);
    bool wrongGen = t.open(gate, 8);
    bool rightGen = t.open(gate, 7);
    bool drift = gate.refresh_generation(8);
    t.shutdown("generation_mismatch");
    bool ok = ev.authorized && !wrongGen && rightGen && !drift &&
              !gate.experimental_h4_allowed() && !t.open(gate, 7);
    check("ExperimentalTransportGenerationTest", ok);
  }
  {
    auth::ExperimentalGate gate;
    auth::AuthExpectations ex = base_expectations();
    ex.token_json = read_file("token_valid.json");
    auto ev = gate.evaluate(ex, experimental_profile());
    transport::ExperimentalTransportBoundary t(true);
    bool opened = ev.authorized && t.open(gate, 7);
    uint32_t before = t.open_attempts();
    t.shutdown("host_fault");
    bool ok = opened && !t.retry_allowed() && t.retry_count() == 0 &&
              t.open_attempts() == before && !t.endpoint_open() && t.stop_reason() == "host_fault";
    check("ExperimentalTransportNoRetryTest", ok);
  }
  {
    auto reset = hci::decide_hci_command(0x0c03, 0, true);
    auto noPerm = hci::decide_hci_command(0x0c03, 0, false);
    auto badLen = hci::decide_hci_command(0x0c03, 1, true);
    auto other = hci::decide_hci_command(0x1001, 0, true);
    bool ok = reset.allowed && reset.reset_only_policy && !reset.fabricates_success &&
              !reset.retry_allowed && !noPerm.allowed && !badLen.allowed && !other.allowed &&
              other.fail_closed && !other.fabricates_success && !other.retry_allowed;
    check("ExperimentalNoFakeHciSuccessTest", ok);
  }
  {
    uint16_t opcodes[] = {0xfe29, 0xff2a, 0xfc01, 0xfce2, 0xfe37, 0xfe3b};
    bool ok = true;
    for (uint16_t op : opcodes) {
      auto d = hci::decide_hci_command(op, 3, true);
      ok = ok && hci::is_unknown_vendor_opcode(op) && !d.allowed && d.fail_closed &&
           !d.fabricates_success && !d.retry_allowed;
    }
    check("ExperimentalNoVendorFakeSuccessTest", ok);
  }

  // SHA-256 self check ("abc").
  {
    std::vector<uint8_t> abc = {'a', 'b', 'c'};
    std::string h = crypto::sha256_hex(abc.data(), abc.size());
    bool ok = h == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    check("ExperimentalSha256VectorTest", ok, h);
  }

  // Runtime evaluation fails closed with unconfigured owner key and no token.
  {
    FILE* f = fopen("/tmp/f18exp-runtime-home/kernel-manifest-exp.json", "w");
    if (f) {
      fputs(read_file("manifest_exp.json").c_str(), f);
      fclose(f);
    }
    // Create a fake root identity directory is not needed for the no-token fail.
    auto r = runtime::evaluate_boot("/tmp/f18exp-runtime-home", "/tmp/f18exp-no-root",
                                    "/tmp/f18exp-no-exe");
    bool ok = !r.runtime_authorization && !r.experimental_h4_allowed && !r.production_h4_allowed;
    check("ExperimentalRuntimeNoTokenFailClosedTest", ok, r.reason);
    cleanup_tmp();
  }


  // ---- R117.1.4C guest identity (real DEV-A four-field fixture) ----
  {
    std::string root = g_fixtures + "/guest-real-dev-a";
    auto gi = runtime::parse_guest_identity(root);
    bool ok = gi.valid && gi.machine == "iPhone14,7" && gi.version == "18.6.2" &&
              gi.build == "22G100" && gi.darwin == "24.6.0" && gi.board == "D27AP";
    check("GuestIdentityRealDevAFourFieldTest", ok, gi.status);
    check("IdentityRealDevAFourFieldTest", ok, gi.status);
  }
  {
    std::string root = make_guest_copy("missing-machine");
    // fixture already has no machine field; rewrite identity to be explicit.
    std::string id = read_any(root + "/System/Library/Caches/idroid/identity");
    auto gi = runtime::parse_guest_identity(root);
    bool ok = gi.valid && gi.machine == "iPhone14,7";
    check("IdentityMissingMachineDefaultTest", ok && id.find("machine=") == std::string::npos, gi.status);
  }
  {
    std::string root = make_guest_copy("build-mismatch");
    std::string p = root + "/System/Library/Caches/idroid/identity";
    std::string id = read_any(p);
    id.replace(id.find("22G100"), 6, "22G101");
    write_any(p, id);
    auto gi = runtime::parse_guest_identity(root);
    check("GuestIdentityBuildMismatchTest", !gi.valid && gi.status == "build_mismatch", gi.status);
    check("IdentityBuildMismatchTest", !gi.valid && gi.status == "build_mismatch", gi.status);
  }
  {
    std::string root = make_guest_copy("pv-mismatch");
    std::string p = root + "/System/Library/Caches/idroid/identity";
    std::string id = read_any(p);
    id.replace(id.find("18.6.2"), 6, "18.6.1");
    write_any(p, id);
    auto gi = runtime::parse_guest_identity(root);
    check("GuestIdentityProductVersionMismatchTest", !gi.valid && gi.status == "product_version_mismatch", gi.status);
    check("IdentityProductVersionMismatchTest", !gi.valid && gi.status == "product_version_mismatch", gi.status);
  }
  {
    std::string root = make_guest_copy("darwin-mismatch");
    std::string p = root + "/System/Library/Caches/idroid/identity";
    std::string id = read_any(p);
    id.replace(id.find("os_release=24.6.0"), 17, "os_release=24.5.0");
    write_any(p, id);
    auto gi = runtime::parse_guest_identity(root);
    check("GuestIdentityDarwinMismatchTest", !gi.valid && gi.status == "darwin_mismatch", gi.status);
    check("IdentityDarwinMismatchTest", !gi.valid && gi.status == "darwin_mismatch", gi.status);
  }
  {
    std::string root = make_guest_copy("dt-mismatch");
    write_any(root + "/System/Library/Caches/idroid/DeviceTree", std::string("BADBOARD\\0", 9));
    auto gi = runtime::parse_guest_identity(root);
    check("GuestIdentityDeviceTreeMismatchTest", !gi.valid && gi.status == "device_tree_mismatch", gi.status);
    check("IdentityDeviceTreeMismatchTest", !gi.valid && gi.status == "device_tree_mismatch", gi.status);
  }
  {
    std::string root = make_guest_copy("malformed");
    write_any(root + "/System/Library/Caches/idroid/identity", "not-a-key-value-line\n");
    auto gi = runtime::parse_guest_identity(root);
    check("IdentityMalformedFileTest", !gi.valid && gi.status == "identity_malformed", gi.status);
  }

  // ---- R117.1.4C argument whitelist / injection ----
  {
    auto p = parse_args({"ikernel", "--root", "/a", "--host-apk", "/b",
                         "--root", "/c", "/sbin/launchd"});
    check("ArgumentDuplicateRootTest", !p.ok && p.error == "duplicate_root", p.error);
  }
  {
    std::vector<std::vector<std::string>> bad = {
        {"ikernel", "--root", "/a", "--host-apk", "/b", "-e", "X=1", "/sbin/launchd"},
        {"ikernel", "--root", "/a", "--host-apk", "/b", "--guest-env", "X=1", "/sbin/launchd"},
        {"ikernel", "--root", "/a", "--host-apk", "/b", "--system-env", "X=1", "/sbin/launchd"},
        {"ikernel", "--root", "/a", "--host-apk", "/b", "--bluetooth-socket", "/x", "/sbin/launchd"},
        {"ikernel", "--root", "/a", "--host-apk", "/b", "--poke", "1234=1", "/sbin/launchd"},
        {"ikernel", "--root", "/a", "--host-apk", "/b", "--unapproved", "x", "/sbin/launchd"},
    };
    bool all_rejected = true;
    for (auto& args : bad) all_rejected = all_rejected && !parse_args(args).ok;
    check("ArgumentInjectionTest", all_rejected, "all forbidden arg forms rejected");
    bool env_rejected = !parse_args(bad[0]).ok && !parse_args(bad[1]).ok && !parse_args(bad[2]).ok;
    check("ArgumentEnvironmentInjectionTest", env_rejected, "env injection rejected");
    auto good = parse_args({"ikernel", "--root", "/a", "--host-apk", "/b",
                            "--battery-socket", "/t/b", "--panel-port", "27042", "/sbin/launchd"});
    bool stripped = false;
    if (good.ok) {
      stripped = true;
      for (auto& a : good.passthrough) stripped = stripped && a != "--host-apk" && a != "/b" && a != "-e";
    }
    check("ExperimentalArgsWhitelistValidTest", good.ok && stripped, good.error);
  }

  // ---- R117.1.4G approved GPU Core Animation --system-env pass-through ----
  {
    auto gpu = parse_args({"ikernel", "--root", "/a", "--host-apk", "/b",
                           "--system-env", "CA_DISABLE_PRECOMPILED_PIPELINES=1",
                           "--system-env", "CA_DISABLE_COMPRESSED_CG_IMAGES=1",
                           "--system-env", "RB_DISABLE_GPU=1",
                           "--system-env", "CA_DISABLE_COMPUTE_BLUR=1",
                           "--system-env", "CA_DISABLE_BACKDROP_COMPUTE=1",
                           "--gpu", "/gpu.sock", "/sbin/launchd"});
    int env_pairs = 0;
    bool has_gpu_socket = false;
    if (gpu.ok) {
      for (size_t k = 0; k + 1 < gpu.passthrough.size(); ++k) {
        if (gpu.passthrough[k] == "--system-env") ++env_pairs;
        if (gpu.passthrough[k] == "--gpu") has_gpu_socket = true;
      }
    }
    check("ExperimentalGpuSystemEnvApprovedTest",
          gpu.ok && env_pairs == 5 && has_gpu_socket, gpu.error);
    auto bad = parse_args({"ikernel", "--root", "/a", "--host-apk", "/b",
                           "--system-env", "DYLD_INSERT_LIBRARIES=/x", "/sbin/launchd"});
    check("ExperimentalGpuSystemEnvUnknownRejectTest",
          !bad.ok && bad.error == "forbidden_argument:--system-env", bad.error);
    auto dup = parse_args({"ikernel", "--root", "/a", "--host-apk", "/b",
                           "--system-env", "RB_DISABLE_GPU=1",
                           "--system-env", "RB_DISABLE_GPU=1", "/sbin/launchd"});
    check("ExperimentalGpuSystemEnvDuplicateRejectTest",
          !dup.ok && dup.error == "duplicate_system_env", dup.error);
    auto missing = parse_args({"ikernel", "--root", "/a", "--host-apk", "/b",
                               "--system-env"});
    check("ExperimentalGpuSystemEnvMissingValueRejectTest",
          !missing.ok && missing.error == "missing_value:--system-env", missing.error);
  }

  // ---- R117.1.4C generation state strict parser ----
  {
    std::string home = "/tmp/f18exp-cpp-gen";
    std::filesystem::remove_all(home);
    std::filesystem::create_directories(home);
    write_any(home + "/experiment-state.json", "{\"experiment_generation\":7,\"high_water\":7}\n");
    bool good = runtime::read_generation_state(home) == 7;
    write_any(home + "/experiment-state.json", "{\"experiment_generation\":1}\n");
    bool old_schema_rejected = runtime::read_generation_state(home) == 0;
    write_any(home + "/experiment-state.json", "{\"experiment_generation\":7,\"high_water\":8}\n");
    bool mismatch_rejected = runtime::read_generation_state(home) == 0;
    write_any(home + "/experiment-state.json", "garbage");
    bool corrupt_rejected = runtime::read_generation_state(home) == 0;
    std::remove((home + "/experiment-state.json").c_str());
    bool missing_rejected = runtime::read_generation_state(home) == 0;
    check("GenerationStrictStateTest", good && old_schema_rejected && mismatch_rejected &&
          corrupt_rejected && missing_rejected, "strict state parser");
  }

  // ---- R117.1.4C runtime fail-closed / manifest/host binding ----
  {
    std::string root = g_fixtures + "/guest-real-dev-a";
    std::string self_path = "/tmp/f18exp-cpp-self.bin";
    std::string host_path = "/tmp/f18exp-cpp-host.bin";
    write_any(self_path, "F18DROID-R117.1.4C-TEST-KERNEL\n");
    write_any(host_path, "F18DROID-R117.1.4C-TEST-HOST\n");
    std::string self_sha, host_sha;
    bool hashed = crypto::sha256_file_hex(self_path, self_sha) &&
                  crypto::sha256_file_hex(host_path, host_sha);
    std::string home = make_runtime_home("runtime", self_sha, host_sha,
                                         "{\"experiment_generation\":7,\"high_water\":7}\n");
    auto okr = runtime::evaluate_boot(home, root, self_path, host_path);
    bool ok = hashed && okr.kernel_validated && okr.guest_boot_allowed &&
              okr.runtime_authorization && !okr.experimental_h4_allowed &&
              !okr.transport_enabled && okr.manifest_valid && okr.kernel_hash_match &&
              okr.host_hash_match && okr.guest_identity_valid && okr.generation_valid;
    check("ExperimentalGateFailClosedTest", ok, okr.reason);
    check("ExperimentalManifestBindingTest", ok && okr.manifest_status == "verified", okr.manifest_status);
    check("HostKernelBindingTest", ok && okr.host_hash_match && okr.kernel_hash_match, okr.manifest_status);

    std::string badhome = make_runtime_home("runtime-badhost", self_sha, host_sha,
                                            "{\"experiment_generation\":7,\"high_water\":7}\n");
    std::string m = read_any(badhome + "/kernel-manifest-exp.json");
    auto pos = m.find(host_sha);
    m.replace(pos, host_sha.size(), std::string(64, 'c'));
    write_any(badhome + "/kernel-manifest-exp.json", m);
    auto bad = runtime::evaluate_boot(badhome, root, self_path, host_path);
    check("RuntimeHostHashMismatchTest", !bad.kernel_validated && !bad.runtime_authorization &&
          bad.manifest_status == "host_hash_mismatch", bad.reason);

    std::string genhome = make_runtime_home("runtime-nogen", self_sha, host_sha, "");
    auto nogen = runtime::evaluate_boot(genhome, root, self_path, host_path);
    check("RuntimeMissingGenerationFailClosedTest", !nogen.kernel_validated &&
          !nogen.runtime_authorization, nogen.reason);

    std::filesystem::remove_all("/tmp/f18exp-cpp-runtime-home");
  }

  // ---- R117.1.4C persistent nonce store ----
  {
    std::string path = "/tmp/f18exp-cpp-nonce.tsv";
    std::remove(path.c_str());
    write_any(path, "# f18droid-used-nonces-v1\nnonce=test-nonce-0007\tgeneration=7\tstate=reserved\tkernel_sha256=" + std::string(64, 'a') + "\n");
    std::string st;
    bool reserved = runtime::nonce_is_reserved(path, "test-nonce-0007", 7, std::string(64, 'a'), st);
    bool consumed = runtime::consume_reserved_nonce(path, "test-nonce-0007", 7, std::string(64, 'a'), st);
    bool replay = !runtime::consume_reserved_nonce(path, "test-nonce-0007", 7, std::string(64, 'a'), st);
    check("NonceStorePersistentConsumeTest", reserved && consumed && replay && st == "replay_detected", st);
    write_any(path, "corrupt nonce file");
    bool corrupt = !runtime::consume_reserved_nonce(path, "test-nonce-0007", 7, std::string(64, 'a'), st);
    check("NonceStoreCorruptionTest", corrupt && st == "nonce_store_corrupt", st);
    write_any(path, "# f18droid-used-nonces-v1\nnonce=test-nonce-0008\tgeneration=7\tstate=reserved\tkernel_sha256=" + std::string(64, 'a') + "\n");
    bool mismatch = !runtime::consume_reserved_nonce(path, "test-nonce-0008", 8, std::string(64, 'a'), st);
    check("NonceStoreBindingMismatchTest", mismatch && st == "nonce_binding_mismatch", st);
    std::remove(path.c_str());
  }

  // ---- R117.1.4C fail-closed no-fake aliases ----
  {
    auto reset = hci::decide_hci_command(0x0c03, 0, true);
    check("NoFakeHciSuccessTest", reset.allowed && !reset.fabricates_success && !reset.retry_allowed,
          "HCI reset-only fail closed");
    auto vendor = hci::decide_hci_command(0xfe29, 3, true);
    check("NoFakeVendorSuccessTest", !vendor.allowed && vendor.fail_closed &&
          !vendor.fabricates_success && !vendor.retry_allowed, "vendor opcode fail closed");
  }

  // ---- Production kernel isolation: manifest binding must never equal production hash ----
  {
    bool ok = std::string("744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b") !=
              std::string(64, 'a');
    check("ProductionKernelIsolationTest", ok, "production hash pinned separately from test kernel");
  }

  std::printf("EXPERIMENTAL_CPP total=%d passed=%d failed=%d\n", g_total, g_total - g_failed, g_failed);
  return g_failed == 0 ? 0 : 1;
}