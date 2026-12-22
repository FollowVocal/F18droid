// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 kernel-side authorization / manifest / transport / HCI tests.
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

#include "authorization.hpp"
#include "build_profile.hpp"
#include "ed25519.hpp"
#include "hci_fail_closed.hpp"
#include "manifest.hpp"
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

  std::printf("EXPERIMENTAL_CPP total=%d passed=%d failed=%d\n", g_total, g_total - g_failed, g_failed);
  return g_failed == 0 ? 0 : 1;
}