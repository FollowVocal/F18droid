// SPDX-License-Identifier: GPL-3.0-or-later

#include "device_profile.h"

#include <cstring>

namespace idroid::device_profile {
namespace {

const Profile kD27 = {
    "D27",
    "iPhone 14",
    "iPhone14,7",
    "D27AP",
    "A15 / T8110",
    0x8110,
    "MPUX3",       // upstream D27 stock default; region CH/A -> displayed as MPUX3CH/A
    "tiann/iDroid edd386c3405703e831058254b095f45d197e5b71 tools/fwprep/registry.go stock D27 fill; regional/color/storage part numbers vary",
    "A2649",       // upstream D27 stock default
    "CH/A",
    true,
};

// R118 reservation only. Model number / regulatory model and chip-id are intentionally
// nullptr / 0: no verified D93 firmware values are claimed in R117.5.
const Profile kD93 = {
    "D93",
    "iPhone 16 Pro",
    "iPhone17,1",
    "D93AP",
    "A18 Pro / T8140",
    0,
    nullptr,
    nullptr,
    nullptr,
    nullptr,
    false,
};

}  // namespace

const Profile* d27() { return &kD27; }
const Profile* d93() { return &kD93; }

const Profile* for_model(const char* product_type) {
  if (!product_type) return nullptr;
  if (strcmp(product_type, kD27.product_type) == 0) return &kD27;
  if (strcmp(product_type, kD93.product_type) == 0) return &kD93;
  return nullptr;
}

const char* identity_scope_relpath(const Profile& profile) {
  if (strcmp(profile.id, kD27.id) == 0) return "/private/var/db/idroid/device-identity";
  if (strcmp(profile.id, kD93.id) == 0)
    return "/private/var/db/idroid/device-identity-iPhone17_1";
  return nullptr;
}

}  // namespace idroid::device_profile
