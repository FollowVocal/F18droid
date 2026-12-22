// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4A isolated MOCK/design prototype. NOT linked into ikernel.
// No real fd, /dev/idroid-hci*, socket, or Guest process is ever touched.
#pragma once
#include <cstdint>
#include <optional>
#include <string>
#include <vector>
#include "bluetooth_build_profile.hpp"
#include "bluetooth_experimental_gate.hpp"

namespace idroid::bluetooth::r117_1_3_4 {

enum class InitClass {
  MustImplement,        // failure can block initialization; Guest kernel must answer
  HostParticipation,    // requires Android Host panel cooperation for meaningful result
  VendorSpecial,        // build-specific; must not reuse 24B156 semantics
  SafeUnsupported,      // allowed only when Guest safety is confirmed
  Unknown
};

enum class FailureBlocksInit { Unknown, Yes, No };

struct HciInitItem {
  // nullopt = opcode not evidenced; never fill a guessed value.
  std::optional<uint16_t> opcode;
  const char* name = "";
  InitClass classification = InitClass::Unknown;
  FailureBlocksInit failure_blocks_init = FailureBlocksInit::Unknown;
  bool fake_success_forbidden = true;
  bool response_path_static_seen = false;
  const char* call_evidence_22g100 = "UNKNOWN";
  bool f18_has_handling_branch = false;
  const char* response_structure = "UNKNOWN";
  const char* evidence = "UNKNOWN";
  bool opcode_evidence_confirmed = false;
};

inline std::vector<HciInitItem> hciInitMatrix22G100() {
  return {
    {0x0c03, "HCI Reset", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReset + OI_HCICMD_Reset failed; ignore-error string cannot justify fake success", true, "standard Command Complete", "static", true},
    {0x1001, "Read Local Version Information", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadLocalVersionCB @0x1001d8c38", true, "Command Complete", "static", true},
    {0x1002, "Read Local Supported Commands", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadSupportedCommandsCB @0x1001d8c58", true, "Command Complete", "static", true},
    {0x1003, "Read Local Supported Features", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadLocalFeaturesCB @0x1001d8dc8", true, "Command Complete", "static", true},
    {0x1004, "Read Local Extended Features", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadLocalExtendedFeaturesCB @0x1001d8f04", true, "Command Complete", "static", true},
    {0x1005, "Read Buffer Size", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "OI_HCICMD_ReadBufferSize failed / initCmdReadDeviceBufferSizesCB", true, "Command Complete", "static", true},
    {0x1009, "Read BD_ADDR", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadBdAddrCB @0x1001d8cf0; one ignore-error branch string", true, "Command Complete", "static", true},
    {0x0c01, "Set Event Mask", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdWriteEventMaskCb @0x1001d90c8", true, "Command Complete", "static", true},
    {0x0c52, "Set Event Mask Page 2", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdWriteEventMaskPage2Cb @0x1001d9140", true, "Command Complete", "static", true},
    {0x2001, "LE Set Event Mask", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdWriteLeEventMaskCb @0x1001d91b8", true, "Command Complete", "static", true},
    {0x0c14, "Read Local Name", InitClass::HostParticipation, FailureBlocksInit::No, true, true,
     "readLocalNameCompleteCB string; value may be supplied by Guest/Host reference", false, "Command Complete", "static", true},
    {0x0c23, "Read Class of Device", InitClass::HostParticipation, FailureBlocksInit::No, true, true,
     "readClassofDeviceCompleteCB string", false, "Command Complete", "static", true},
    {0x2003, "LE Read Local Supported Features", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadLeLocalSupportedFeaturesCB @0x1001d9040", true, "Command Complete", "static", true},
    {0x2002, "LE Read Buffer Size", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadLeBufferSizeCB @0x1001d93a0", true, "Command Complete", "static", true},
    {0x200f, "LE Read Filter Accept List Size", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadLeFilterAcceptListSizeCB @0x1001d9418", true, "Command Complete", "static", true},
    {0x201c, "LE Read Supported States", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdReadLeSupportedStatesCB @0x1001d93dc", true, "Command Complete", "static", true},
    {0x0c56, "Write Simple Pairing Mode", InitClass::MustImplement, FailureBlocksInit::No, true, true,
     "initCmdWriteSspCb @0x1001d9230", true, "Command Complete", "static", true},
    {0x0c6d, "Write LE Host Supported", InitClass::MustImplement, FailureBlocksInit::Yes, true, true,
     "initCmdWriteLeSupportCB @0x1001d925c", true, "Command Complete", "static", true},
    {0xfe29, "Vendor 0xfe29 BD_VSC_HP_EDR_HDR", InitClass::VendorSpecial, FailureBlocksInit::Unknown, true, true,
     "22G100 index95 0x10016acc0 fixed 3B; field names unconfirmed -> Unsupported", false, "UNKNOWN", "static", true},
    {0xff2a, "Vendor 0xff2a BD_VSC_WRITE_HI_PRIO_CONN", InitClass::VendorSpecial, FailureBlocksInit::Unknown, true, true,
     "22G100 index4 0x100163624 fixed 3B; field names unconfirmed -> Unsupported", false, "UNKNOWN", "static", true},
    // New UNKNOWN inventory entries. No guessed opcode is filled in.
    {std::nullopt, "LE Read Buffer Size V2", InitClass::Unknown, FailureBlocksInit::Unknown, true, false,
     "response switch candidate 0x2060 @0x10053a314 only; no send path/callback link", false,
     "UNKNOWN", "UNKNOWN: 0x2060 is a response-switch candidate only, not a confirmed command opcode", false},
    {std::nullopt, "LE Read Periodic Advertising List Size", InitClass::Unknown, FailureBlocksInit::Unknown, true, false,
     "string OI_HCICMD_ReadPeriodicAdvListSize @0x10088e7d2; initCmdReadLePAListSizeCB @0x1001d9588/58c", false,
     "UNKNOWN", "UNKNOWN: callback exists, opcode/send path not recovered", false},
    {std::nullopt, "LE Set Host Feature CIS", InitClass::Unknown, FailureBlocksInit::Unknown, true, false,
     "string initCmdLeSetHostFeatureLeCisCB @0x1001d95a4/5a8", false,
     "UNKNOWN", "UNKNOWN: callback exists, opcode/send path not recovered", false},
    // Other opcodes seen only in the 22G100 response switch at 0x10053a12c.
    {0x2007, "UNKNOWN_22G100_SWITCH_0x2007", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x201b, "UNKNOWN_22G100_SWITCH_0x201b", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x202f, "UNKNOWN_22G100_SWITCH_0x202f", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x2035, "UNKNOWN_22G100_SWITCH_0x2035", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x2036, "UNKNOWN_22G100_SWITCH_0x2036", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x2037, "UNKNOWN_22G100_SWITCH_0x2037", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x2039, "UNKNOWN_22G100_SWITCH_0x2039", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x203a, "UNKNOWN_22G100_SWITCH_0x203a", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
    {0x2042, "UNKNOWN_22G100_SWITCH_0x2042", InitClass::Unknown, FailureBlocksInit::Unknown, true, true,
     "0x10053a12c response switch; no send path, no F18 case", false, "UNKNOWN", "static response switch only", true},
  };
}

struct ResetEffect {
  bool clears_central = false;
  bool clears_classic = false;
  bool clears_accessory = false;
  bool clears_visibility = false;
  bool preserves_bd_addr = false;
  bool resets_scanning = false;
  bool resets_pairing = false;
  bool affects_transport_fd = false;
  bool clears_name_class_eir = false;
};

inline ResetEffect resetEffectProductionF18() {
  ResetEffect e;
  e.clears_central = true;
  e.clears_classic = true;
  e.clears_accessory = true;
  e.clears_visibility = true;
  e.preserves_bd_addr = true;
  e.resets_scanning = true;
  e.resets_pairing = true;
  e.affects_transport_fd = false;
  e.clears_name_class_eir = true;
  return e;
}

inline ResetEffect resetEffect22G100UnknownModel() { return ResetEffect{}; }

struct TransportOpenPolicy {
  bool allow_mock_transport = false;
  // Real device endpoints are never allowed by this prototype.
  bool allow_real_device = false;
};

enum class TransportRoute { Rejected, IsolatedMock, ProductionUpstreamSelected };

struct TransportOpenResult {
  TransportRoute route = TransportRoute::Rejected;
  bool open_in = false;
  bool open_out = false;
  bool mock_worker_running = false;
  bool first_endpoint_rolled_back = false;
  const char* reason = "rejected";
};

// Pure MOCK transport lifecycle model. No file descriptor or device path exists.
// Every open/read/write re-checks build, explicit authorization, generation and policy.
class MockH4Transport {
 public:
  bool open_in = false;
  bool open_out = false;
  bool in_fd_open = false;
  bool out_fd_open = false;
  bool worker_running = false;
  int writes = 0;
  int reads = 0;
  int leaked_fds = 0;
  uint64_t generation = 0;
  uint64_t authorization_serial = 0;
  std::string last_error;

  TransportOpenResult openEndpoints(const BluetoothBuildProfile& profile,
                                    const BluetoothExperimentalGate& gate,
                                    const ExperimentAuthorization& auth,
                                    const TransportOpenPolicy& policy,
                                    uint64_t guest_generation,
                                    bool fail_in = false, bool fail_out = false) {
    stop();
    TransportOpenResult r;
    if (policy.allow_real_device) {
      r.reason = "real device endpoints forbidden by policy";
      last_error = r.reason;
      return r;
    }
    if (!profile.valid || profile.build == BuildId::Unknown) {
      r.reason = "unknown build rejected";
      last_error = r.reason;
      return r;
    }
    if (profile.build == BuildId::Build24B156) {
      // 24B156 never inherits 22G100 experimental authorization. Only the
      // independent production gate may select the upstream path (not mocked here).
      if (!profile.is24B156() || !gate.productionH4Allowed(profile)) {
        r.reason = "24B156 production gate closed";
        last_error = r.reason;
        return r;
      }
      r.route = TransportRoute::ProductionUpstreamSelected;
      r.reason = "production upstream path selected; no mock/real endpoint opened";
      return r;
    }
    if (!policy.allow_mock_transport) {
      r.reason = "mock transport policy not enabled";
      last_error = r.reason;
      return r;
    }
    if (!gate.experimentalH4Allowed(profile, auth)) {
      r.reason = auth.revoked ? "authorization revoked" : "experimental authorization required";
      last_error = r.reason;
      return r;
    }
    if (guest_generation == 0) {
      r.reason = "invalid generation";
      last_error = r.reason;
      return r;
    }
    if (fail_in) {
      r.reason = "open -in failed";
      last_error = r.reason;
      return r;
    }
    in_fd_open = true;
    open_in = true;
    if (fail_out) {
      // Roll back the first endpoint: no fd and no worker survive.
      stop();
      r.first_endpoint_rolled_back = true;
      r.reason = "open -out failed; first endpoint rolled back";
      last_error = r.reason;
      return r;
    }
    out_fd_open = true;
    open_out = true;
    worker_running = true;
    generation = guest_generation;
    authorization_serial = auth.serial;
    r.route = TransportRoute::IsolatedMock;
    r.open_in = true;
    r.open_out = true;
    r.mock_worker_running = true;
    r.reason = "isolated MOCK transport opened";
    return r;
  }

  // Must be called with the current profile/auth/generation before any I/O.
  // Revocation or generation change tears down the existing MOCK transport.
  bool refreshValidity(const BluetoothBuildProfile& profile,
                       const BluetoothExperimentalGate& gate,
                       const ExperimentAuthorization& auth,
                       uint64_t current_generation) {
    if (!worker_running && !open_in && !open_out) return false;
    if (!gate.experimentalH4Allowed(profile, auth) ||
        auth.serial != authorization_serial ||
        current_generation != generation) {
      last_error = (!gate.experimentalH4Allowed(profile, auth))
                       ? "authorization invalidated existing transport"
                       : "guest generation changed; transport invalidated";
      stop();
      return false;
    }
    return true;
  }

  bool writeCommandFrame(const BluetoothBuildProfile& profile,
                         const BluetoothExperimentalGate& gate,
                         const ExperimentAuthorization& auth,
                         uint64_t current_generation) {
    if (!refreshValidity(profile, gate, auth, current_generation)) return false;
    if (!worker_running || !open_in) return false;
    ++writes;
    return true;
  }

  bool writeEventFrame(const BluetoothBuildProfile& profile,
                       const BluetoothExperimentalGate& gate,
                       const ExperimentAuthorization& auth,
                       uint64_t current_generation) {
    if (!refreshValidity(profile, gate, auth, current_generation)) return false;
    if (!worker_running || !open_out) return false;
    ++reads;
    return true;
  }

  void peerEof() { stop(); }

  void stop() {
    open_in = open_out = false;
    in_fd_open = out_fd_open = false;
    worker_running = false;
    leaked_fds = 0;
  }
};

}  // namespace idroid::bluetooth::r117_1_3_4
