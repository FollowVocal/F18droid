// SPDX-License-Identifier: GPL-3.0-or-later

// Single Guest identity facade (DeviceIdentity Manager). All Guest-facing system
// interfaces read the profile, serial, UUID, ECID, MLB and MACs through this module so
// Settings/About, MobileGestalt, IOKit, gethostuuid and sysctl cannot drift apart.
#pragma once

#include <cstddef>
#include <cstdint>

#include "device_profile.h"

namespace idroid::device_identity {

// Loads/creates the persisted per-installation identity for the active profile. Must be
// called once at startup before the first Guest fork.
void init(bool* created = nullptr);

void reset_for_test();
void sync_mobilegestalt_cache(const char* root);

bool active();
bool read_failed();
const device_profile::Profile& profile();

const char* serial();
const char* mlb();
const char* uuid_str();
const uint8_t* uuid_bytes();
uint64_t ecid();
const uint8_t* mac_wifi();
const uint8_t* mac_bt();
const uint8_t* mac_eth();

// SoC model chip-id (D27 = 0x8110, D93 = 0x8140). This is fixed by the Profile and is
// distinct from ecid(), which is the per-install random unique-chip-id (upstream naming).
uint32_t chip_id();

// Returns true when the active persisted identity is well-formed and consistent with
// the selected profile. `why` receives a short reason on failure (optional).
bool consistent(char* why, size_t cap);

}  // namespace idroid::device_identity
