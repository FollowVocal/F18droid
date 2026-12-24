// SPDX-License-Identifier: GPL-3.0-or-later

// Hardware model profiles for the Guest device identity system.
//
// R117.5 enables only the D27 / iPhone 14 profile. D93 / iPhone 16 Pro is present as a
// data-and-interface reservation for R118: no kernel, GPU, camera or install path selects
// it in this branch. Identity generation is hardware-profile driven and must never be
// shared between profiles; see device_identity_scope_relpath().
#pragma once

#include <cstdint>

namespace idroid::device_profile {

struct Profile {
  const char* id;                 // internal stable key, e.g. "D27"
  const char* product_name;       // marketing name shown in Settings
  const char* product_type;       // DeviceTree model / hw.product, e.g. "iPhone14,7"
  const char* board_config;       // DeviceTree board / hw.model, e.g. "D27AP"
  const char* soc;                // "A15 / T8110"
  uint32_t chip_id;               // SoC chip-id, e.g. 0x8110; NOT the random ECID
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
