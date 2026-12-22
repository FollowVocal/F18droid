// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4 isolated MOCK/design prototype. NOT linked into ikernel.
// No real H4 endpoint, BluetoothAdapter, IOKit service, or guest process is accessed.
#pragma once
#include <cstdint>
#include <string>

namespace idroid::bluetooth::r117_1_3_4 {

enum class BuildId { Unknown, Build24B156, Build22G100 };
enum class EvidenceState { Unknown, StaticOnly, MockVerified, NeedDevice, DeviceVerified };

// Capability fields are deliberately separate. There is no single
// "bluetoothSupported" boolean: static parser presence does not imply H4 runtime,
// approval, vendor completeness, IOKit verification, or experimental authorization.
struct H4CapabilityFields {
  bool virtual_transport_parser_present = false;
  bool h4_runtime_supported = false;      // runtime true only when proven
  bool h4_approved = false;               // production H4 gate
  bool vendor_commands_complete = false;
  bool iokit_profile_verified = false;
  bool bluetooth_manager_verified = false;
  bool host_panel_available = false;
  bool experimental_h4_authorized = false;
};

struct BluetoothBuildProfile {
  bool valid = false;
  BuildId build = BuildId::Unknown;
  std::string machine;
  std::string os_build;
  std::string darwin;
  H4CapabilityFields caps;

  bool is22G100() const { return valid && build == BuildId::Build22G100; }
  bool is24B156() const { return valid && build == BuildId::Build24B156; }
  const char* buildName() const {
    switch (build) {
      case BuildId::Build22G100: return "22G100";
      case BuildId::Build24B156: return "24B156";
      default: return "UNKNOWN";
    }
  }
};

// Exact target-build matching. Any mismatch or unknown build is fail-closed.
inline BluetoothBuildProfile selectProfile(const std::string& machine,
                                           const std::string& os_build,
                                           const std::string& darwin) {
  BluetoothBuildProfile p;
  p.machine = machine;
  p.os_build = os_build;
  p.darwin = darwin;
  if (machine == "iPhone14,7" && os_build == "24B156" && darwin == "24.5.0") {
    p.valid = true;
    p.build = BuildId::Build24B156;
    p.caps.virtual_transport_parser_present = true;
    p.caps.h4_runtime_supported = true;
    p.caps.h4_approved = true;
    p.caps.vendor_commands_complete = true;
    p.caps.iokit_profile_verified = true;
    p.caps.bluetooth_manager_verified = true;
    p.caps.host_panel_available = true;
    p.caps.experimental_h4_authorized = false;
    return p;
  }
  if (machine == "iPhone14,7" && os_build == "22G100" && darwin == "24.6.0") {
    p.valid = true;
    p.build = BuildId::Build22G100;
    // Parser is structurally present in this build's bluetoothd, but H4 runtime
    // and production approval remain UNKNOWN/false until device evidence.
    p.caps.virtual_transport_parser_present = true;
    p.caps.h4_runtime_supported = false;
    p.caps.h4_approved = false;
    p.caps.vendor_commands_complete = false;
    p.caps.iokit_profile_verified = false;
    p.caps.bluetooth_manager_verified = false;
    p.caps.host_panel_available = true;
    p.caps.experimental_h4_authorized = false;
    return p;
  }
  p.valid = false;
  p.build = BuildId::Unknown;
  p.caps = {};
  return p;
}

// Guest-provided identity is never authoritative for gate decisions. This helper
// is used by MOCK tests to prove that arbitrary strings/overrides cannot turn on H4.
inline BluetoothBuildProfile selectProfileAllowingNoOverride(
    const std::string& machine, const std::string& os_build,
    const std::string& darwin, const std::string& /*untrusted_env_or_override*/) {
  return selectProfile(machine, os_build, darwin);
}

}  // namespace idroid::bluetooth::r117_1_3_4
