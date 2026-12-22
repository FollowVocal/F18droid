// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4A isolated MOCK/design prototype. NOT linked into ikernel.
// No real IOKit registry/service is accessed. Evidence is never inherited across builds.
#pragma once
#include <map>
#include <string>
#include "bluetooth_build_profile.hpp"

namespace idroid::bluetooth::r117_1_3_4 {

enum class CFKind { Unknown, Number, String };

// Per-field evidence. There is deliberately no MOCK_VERIFIED state:
// running a MOCK test can never promote static/source evidence to runtime evidence.
enum class FieldEvidence { Unknown, StaticObserved, SourceConfirmed, RuntimeVerified };

inline bool isRuntimeVerified(FieldEvidence e) {
  return e == FieldEvidence::RuntimeVerified;
}

struct HWIdentifierSpec {
  const char* key = "";
  CFKind kind = CFKind::Unknown;
  FieldEvidence evidence = FieldEvidence::Unknown;
  bool required_known = false;
  bool required = false;
  const char* missing_behavior = "UNKNOWN";
  const char* default_value = "NONE";
};

struct BluetoothIOKitProfile {
  BuildId build = BuildId::Unknown;
  FieldEvidence apple_oly_hal = FieldEvidence::Unknown;
  FieldEvidence apple_sunrise_bluetooth = FieldEvidence::Unknown;
  // Retain 2B/2D conclusion: Sunrise is an independent PCIe SRS/timesync path,
  // never an AppleOLYHAL fallback/replacement node.
  bool apple_sunrise_is_olyhal_fallback = false;
  FieldEvidence apple_bluetooth_module = FieldEvidence::Unknown;
  FieldEvidence apple_converged_ipc_oly_bt_control = FieldEvidence::Unknown;
  FieldEvidence apple_bthci_uc = FieldEvidence::Unknown;
  FieldEvidence apple_btmgmt_uc = FieldEvidence::Unknown;
  FieldEvidence apple_bluetooth_module_user_client = FieldEvidence::Unknown;
  FieldEvidence apple_converged_ipc_user_client = FieldEvidence::Unknown;
  FieldEvidence userclient_ioserviceopen_binding_confirmed = FieldEvidence::Unknown;
  FieldEvidence runtime_registry_verified = FieldEvidence::Unknown;
  FieldEvidence profile_verified = FieldEvidence::Unknown;
  bool may_create_unverified_service = false;
  HWIdentifierSpec hw[6];

  const HWIdentifierSpec* find(const std::string& key) const {
    for (const auto& s : hw) if (key == s.key) return &s;
    return nullptr;
  }
};

// 22G100 profile: built solely from 22G100 bluetoothd static evidence.
// No field is copied from, or shared with, the 24B156 constructor.
inline BluetoothIOKitProfile makeIOKitProfile22G100() {
  BluetoothIOKitProfile p;
  p.build = BuildId::Build22G100;
  p.apple_oly_hal = FieldEvidence::StaticObserved;
  p.apple_sunrise_bluetooth = FieldEvidence::StaticObserved;
  p.apple_sunrise_is_olyhal_fallback = false;
  p.apple_bluetooth_module = FieldEvidence::StaticObserved;
  p.apple_converged_ipc_oly_bt_control = FieldEvidence::StaticObserved;
  // Embedded plist references only; no IOServiceOpen binding is proven.
  p.apple_bthci_uc = FieldEvidence::StaticObserved;
  p.apple_btmgmt_uc = FieldEvidence::StaticObserved;
  p.apple_bluetooth_module_user_client = FieldEvidence::StaticObserved;
  p.apple_converged_ipc_user_client = FieldEvidence::StaticObserved;
  p.userclient_ioserviceopen_binding_confirmed = FieldEvidence::Unknown;
  p.runtime_registry_verified = FieldEvidence::Unknown;
  p.profile_verified = FieldEvidence::Unknown;
  p.may_create_unverified_service = false;
  p.hw[0] = {"C", CFKind::Number, FieldEvidence::SourceConfirmed, true, true,
             "fail: Failed to get chipset(C) from HWIdentifiers property", "NONE"};
  p.hw[1] = {"s", CFKind::String, FieldEvidence::StaticObserved, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[2] = {"P", CFKind::String, FieldEvidence::StaticObserved, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[3] = {"V", CFKind::String, FieldEvidence::StaticObserved, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[4] = {"M", CFKind::String, FieldEvidence::StaticObserved, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[5] = {"m", CFKind::String, FieldEvidence::StaticObserved, false, false, "UNKNOWN", "UNKNOWN"};
  return p;
}

// 24B156 profile: built solely from the F18 upstream 24B156 source evidence in
// kernel/iokit.cpp (AppleOLYHAL + HWIdentifiers C/s/P/V, AppleBluetoothModule,
// AppleConvergedIPCOLYBTControl). It does not call makeIOKitProfile22G100().
// M/m, Sunrise and UserClients have no independent 24B156 evidence and stay
// Unknown; nothing here is promoted to RuntimeVerified by upstream H4 success.
inline BluetoothIOKitProfile makeIOKitProfile24B156() {
  BluetoothIOKitProfile p;
  p.build = BuildId::Build24B156;
  p.apple_oly_hal = FieldEvidence::SourceConfirmed;
  p.apple_sunrise_bluetooth = FieldEvidence::Unknown;
  p.apple_sunrise_is_olyhal_fallback = false;
  p.apple_bluetooth_module = FieldEvidence::SourceConfirmed;
  p.apple_converged_ipc_oly_bt_control = FieldEvidence::SourceConfirmed;
  p.apple_bthci_uc = FieldEvidence::Unknown;
  p.apple_btmgmt_uc = FieldEvidence::Unknown;
  p.apple_bluetooth_module_user_client = FieldEvidence::Unknown;
  p.apple_converged_ipc_user_client = FieldEvidence::Unknown;
  p.userclient_ioserviceopen_binding_confirmed = FieldEvidence::Unknown;
  p.runtime_registry_verified = FieldEvidence::Unknown;
  p.profile_verified = FieldEvidence::Unknown;
  p.may_create_unverified_service = false;
  p.hw[0] = {"C", CFKind::Number, FieldEvidence::SourceConfirmed, false, false, "UNKNOWN", "NONE"};
  p.hw[1] = {"s", CFKind::String, FieldEvidence::SourceConfirmed, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[2] = {"P", CFKind::String, FieldEvidence::SourceConfirmed, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[3] = {"V", CFKind::String, FieldEvidence::SourceConfirmed, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[4] = {"M", CFKind::Unknown, FieldEvidence::Unknown, false, false, "UNKNOWN", "UNKNOWN"};
  p.hw[5] = {"m", CFKind::Unknown, FieldEvidence::Unknown, false, false, "UNKNOWN", "UNKNOWN"};
  return p;
}

// MOCK observation cannot promote evidence. Tests call this to prove a MOCK run
// returns the same evidence state and never creates RuntimeVerified.
inline FieldEvidence mockObservation(FieldEvidence current) { return current; }

// Backwards-compatible explicit entry points; each returns a fresh independent value.
inline BluetoothIOKitProfile iokitProfile22G100() { return makeIOKitProfile22G100(); }
inline BluetoothIOKitProfile iokitProfile24B156() { return makeIOKitProfile24B156(); }

// Fail-closed: only RuntimeVerified + explicit policy false allows creation.
// No MOCK profile can satisfy this in this round.
inline bool mayCreateService(const BluetoothIOKitProfile& p) {
  return p.may_create_unverified_service || isRuntimeVerified(p.profile_verified);
}

enum class HWIdentifierValidation { Ok, RetryMissingDictionary, FailMissingC, FailWrongType };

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
