// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4 isolated MOCK/design prototype. NOT linked into ikernel.
#pragma once
#include <map>
#include <string>
#include "bluetooth_build_profile.hpp"

namespace idroid::bluetooth::r117_1_3_4 {

enum class CFKind { Unknown, Number, String };

struct HWIdentifierSpec {
  const char* key = "";
  CFKind kind = CFKind::Unknown;
  bool static_observed = false;
  bool required_known = false;
  bool required = false;
  bool runtime_value_verified = false;
  const char* missing_behavior = "UNKNOWN";
  const char* default_value = "NONE";
};

struct BluetoothIOKitProfile {
  BuildId build = BuildId::Unknown;
  bool apple_oly_hal = false;
  bool apple_sunrise_bluetooth = false;
  // Retain 2B/2D conclusion: Sunrise is an independent PCIe SRS/timesync path,
  // never an AppleOLYHAL fallback/replacement node.
  bool apple_sunrise_is_olyhal_fallback = false;
  bool apple_bluetooth_module = false;
  bool apple_converged_ipc_oly_bt_control = false;
  bool apple_bthci_uc = false;
  bool apple_btmgmt_uc = false;
  bool apple_bluetooth_module_user_client = false;
  bool apple_converged_ipc_user_client = false;
  bool userclient_ioserviceopen_binding_confirmed = false;
  bool runtime_registry_verified = false;
  bool profile_verified = false;
  bool may_create_unverified_service = false;
  HWIdentifierSpec hw[6];

  const HWIdentifierSpec* find(const std::string& key) const {
    for (const auto& s : hw) if (key == s.key) return &s;
    return nullptr;
  }
};

inline BluetoothIOKitProfile iokitProfile22G100() {
  BluetoothIOKitProfile p;
  p.build = BuildId::Build22G100;
  p.apple_oly_hal = true;                       // static reference in 22G100 bluetoothd
  p.apple_sunrise_bluetooth = true;             // static reference, separate path
  p.apple_sunrise_is_olyhal_fallback = false;
  p.apple_bluetooth_module = true;              // static class string reference
  p.apple_converged_ipc_oly_bt_control = true;  // static class string reference
  p.apple_bthci_uc = true;                      // embedded plist reference only
  p.apple_btmgmt_uc = true;                     // embedded plist reference only
  p.apple_bluetooth_module_user_client = true;  // embedded plist reference only
  p.apple_converged_ipc_user_client = true;     // embedded plist reference only
  p.userclient_ioserviceopen_binding_confirmed = false;
  p.runtime_registry_verified = false;
  p.profile_verified = false;
  p.may_create_unverified_service = false;
  p.hw[0] = {"C", CFKind::Number, true, true, true, false,
             "fail: Failed to get chipset(C) from HWIdentifiers property", "NONE"};
  p.hw[1] = {"s", CFKind::String, true, false, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[2] = {"P", CFKind::String, true, false, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[3] = {"V", CFKind::String, true, false, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[4] = {"M", CFKind::String, true, false, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[5] = {"m", CFKind::String, true, false, false, false, "UNKNOWN", "UNKNOWN"};
  return p;
}

// Upstream 24B156 reference model. Kept separate; never inherited by 22G100.
inline BluetoothIOKitProfile iokitProfile24B156() {
  BluetoothIOKitProfile p = iokitProfile22G100();
  p.build = BuildId::Build24B156;
  p.userclient_ioserviceopen_binding_confirmed = true;
  p.runtime_registry_verified = true;
  p.profile_verified = true;
  for (auto& s : p.hw) s.runtime_value_verified = true;
  return p;
}

enum class HWIdentifierValidation { Ok, RetryMissingDictionary, FailMissingC, FailWrongType };

// Models the static recovery in 2B: missing HWIdentifiers causes retry; missing C
// fails with "Failed to get chipset(C) from HWIdentifiers property". Other keys'
// requiredness/return behavior remains UNKNOWN until registry/runtime observation.
inline HWIdentifierValidation validateHWIdentifiers(
    bool has_dictionary, const std::map<std::string, CFKind>& values,
    const BluetoothIOKitProfile& profile) {
  if (!has_dictionary) return HWIdentifierValidation::RetryMissingDictionary;
  auto c_it = values.find("C");
  if (c_it == values.end()) return HWIdentifierValidation::FailMissingC;
  for (const auto& spec : profile.hw) {
    auto it = values.find(spec.key);
    if (it != values.end() && spec.kind != CFKind::Unknown && it->second != spec.kind)
      return HWIdentifierValidation::FailWrongType;
  }
  return HWIdentifierValidation::Ok;
}

}  // namespace idroid::bluetooth::r117_1_3_4
