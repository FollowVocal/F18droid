// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4 isolated MOCK/design prototype. NOT linked into ikernel.
#pragma once
#include <cstdint>
#include <string>
#include "bluetooth_build_profile.hpp"

namespace idroid::bluetooth::r117_1_3_4 {

struct ExperimentAuthorization {
  bool granted = false;
  bool revoked = false;
  bool affects_production_gate = false;
  std::string machine;
  std::string os_build;
  std::string darwin;
  uint64_t serial = 0;
};

class BluetoothExperimentalGate {
 public:
  // Production H4 gate is completely independent of experimental authorization.
  bool productionH4Allowed(const BluetoothBuildProfile& p) const {
    return p.valid && p.build == BuildId::Build24B156 && p.caps.h4_approved;
  }

  // Experimental H4 gate is closed in this round and can open only for an exact
  // 22G100 match with an explicit out-of-band authorization token. It never
  // mutates the production gate or the profile capability fields.
  bool experimentalH4Allowed(const BluetoothBuildProfile& p,
                             const ExperimentAuthorization& auth) const {
    if (!p.valid || p.build != BuildId::Build22G100) return false;
    if (!auth.granted || auth.revoked) return false;
    if (auth.affects_production_gate) return false;
    return auth.machine == "iPhone14,7" && auth.os_build == "22G100" &&
           auth.darwin == "24.6.0" && p.machine == auth.machine &&
           p.os_build == auth.os_build && p.darwin == auth.darwin;
  }

  // MOCK helper representing a future explicit project-owner approval. It does
  // not grant production H4 and must not be wired to UI/env/kernel arguments.
  ExperimentAuthorization issueMockAuthorization(const BluetoothBuildProfile& p,
                                                 uint64_t serial) const {
    ExperimentAuthorization a;
    if (!p.valid || p.build != BuildId::Build22G100) return a;
    a.granted = true;
    a.serial = serial;
    a.machine = p.machine;
    a.os_build = p.os_build;
    a.darwin = p.darwin;
    return a;
  }

  void revoke(ExperimentAuthorization& a) const {
    a.granted = false;
    a.revoked = true;
  }
};

struct RollbackReadiness {
  bool snapshot_defined = false;
  bool config_location_defined = false;
  bool temporary_profile_defined = false;
  bool experiment_kernel_defined = false;
  bool host_apk_defined = false;
  bool production_gate_restore_proven = false;
  bool guest_restore_proven = false;
  bool data_integrity_check_proven = false;
  bool stable_1213_restore_proven = false;
  bool allRollbackProven() const {
    return snapshot_defined && config_location_defined && temporary_profile_defined &&
           experiment_kernel_defined && host_apk_defined &&
           production_gate_restore_proven && guest_restore_proven &&
           data_integrity_check_proven && stable_1213_restore_proven;
  }
};

}  // namespace idroid::bluetooth::r117_1_3_4
