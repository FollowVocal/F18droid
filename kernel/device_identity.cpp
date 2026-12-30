// SPDX-License-Identifier: GPL-3.0-or-later

#include "device_identity.h"

#include <cstdio>
#include <cstring>

#include "device_id.h"
#include "identity.h"
#include "log.h"

namespace idroid::device_identity {
namespace {

const device_profile::Profile* active_profile() {
  // Unknown models are refused, never silently mapped to D27/A15.
  return device_profile::for_model(identity::get().machine);
}

bool valid_alpha(const char* s, size_t n) {
  if (!s || strlen(s) != n) return false;
  for (size_t i = 0; i < n; ++i) {
    const unsigned char c = static_cast<unsigned char>(s[i]);
    if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z'))) return false;
  }
  return true;
}

}  // namespace

void init(bool* created) { device_id::init(created); }
void reset_for_test() { device_id::reset_for_test(); }
void sync_mobilegestalt_cache(const char* root) { device_id::sync_mobilegestalt_cache(root); }

bool active() { return device_id::active(); }
bool read_failed() { return device_id::read_failed(); }
const device_profile::Profile& profile() {
  const auto* p = active_profile();
  if (!p) fatal("device_identity: unknown device profile %s", identity::get().machine);
  return *p;
}

const char* serial() { return device_id::serial(false, false); }
const char* mlb() { return device_id::mlb(); }
const char* uuid_str() { return device_id::uuid_str(false); }
const uint8_t* uuid_bytes() { return device_id::uuid_bytes(false); }
uint64_t ecid() { return device_id::ecid(); }
const uint8_t* mac_wifi() { return device_id::mac_wifi(); }
const uint8_t* mac_bt() { return device_id::mac_bt(); }
const uint8_t* mac_eth() { return device_id::mac_eth(); }
uint32_t chip_id() { return profile().chip_id; }

bool consistent(char* why, size_t cap) {
  auto fail = [&](const char* msg) {
    if (why && cap) snprintf(why, cap, "%s", msg);
    return false;
  };
  const auto* known = device_profile::for_model(identity::get().machine);
  if (!known) return fail("unknown device identity profile");
  const auto& p = *known;
  if (!p.enabled) return fail("profile is not enabled in this release");
  if (!active()) return fail("persisted identity is inactive");
  if (!valid_alpha(device_id::serial(), 12)) return fail("serial is not 12 uppercase alphanumeric chars");
  if (!valid_alpha(device_id::mlb(), 17)) return fail("mlb is not 17 uppercase alphanumeric chars");
  const char* u = device_id::uuid_str();
  if (strlen(u) != 36 || u[8] != '-' || u[13] != '-' || u[18] != '-' || u[23] != '-')
    return fail("uuid is not canonical dash-separated form");
  if (device_id::ecid() == 0) return fail("ecid is zero");
  if (p.chip_id == 0) return fail("profile chip-id is unverified");
  if (!device_profile::cpu_profile_consistent(p.cpu, why, cap)) return false;
  if (why && cap) why[0] = '\0';
  return true;
}

}  // namespace idroid::device_identity
