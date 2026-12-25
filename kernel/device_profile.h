// SPDX-License-Identifier: GPL-3.0-or-later

// Hardware model profiles for the Guest device identity system.
//
// R118 enables the verified D27 / iPhone 14 and D93 / iPhone 16 Pro hardware profiles.
// Identity generation is hardware-profile driven and must never be shared between
// profiles; see device_identity_scope_relpath(). Model-number/regulatory fields stay
// UNKNOWN until separate evidence research confirms them.
#pragma once

#include <cstdint>

namespace idroid::device_profile {

struct Profile {
  const char* id;                 // internal stable key, e.g. "D27"
  const char* product_name;       // marketing name shown in Settings
  const char* product_type;       // DeviceTree model / hw.product, e.g. "iPhone14,7"
  const char* board_config;       // DeviceTree board / hw.model, e.g. "D27AP"
  const char* soc;                // "A15 / T8110"
  uint32_t chip_id;               // SoC chip-id, e.g. 0x8110 (D27) / 0x8140 (D93); NOT the random ECID
  uint32_t board_id;              // SoC board-id, e.g. 0x0E (D27) / 0x0C (D93)
  const char* model_number;       // regional part number, nullptr when unverified
  const char* model_number_source; // provenance, nullptr when unverified
  const char* regulatory_model;   // regulatory model, nullptr when unverified
  const char* region_info;        // DeviceTree region-info
  bool enabled;                   // whether this release may select the profile
};

const Profile* d27();
const Profile* d93();
const Profile* for_model(const char* product_type);

// Stable namespace for a profile's persisted identity. D27 keeps upstream's canonical
// path; any other profile gets its own path suffix so switching models cannot inherit
// another profile's serial, UUID, or ECID.
const char* identity_scope_relpath(const Profile& profile);

}  // namespace idroid::device_profile
