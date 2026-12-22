// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 Experimental22G100 build profile. Independent from production gate.
#pragma once
#include <string>

namespace idroid::experimental::h4 {

enum class BuildIdentity {
  UnknownBuild,
  Production22G100,
  Experimental22G100,
  Production24B156,
};

struct BuildProfile {
  BuildIdentity identity = BuildIdentity::UnknownBuild;
  bool valid = false;
  std::string machine;
  std::string os_build;
  std::string darwin;

  bool virtual_transport_parser_present = false;
  bool h4_runtime_supported = false;
  bool h4_production_approved = false;
  bool h4_experimental_compiled = false;
  bool h4_experimental_authorized = false;
  bool vendor_commands_complete = false;
  bool iokit_profile_verified = false;
  bool bluetooth_manager_verified = false;
};

// Exact triple selection. experimental_compiled only selects the independent
// experimental identity for a 22G100 tuple; it never approves production H4.
BuildProfile select_profile(const std::string& machine, const std::string& os_build,
                            const std::string& darwin, bool experimental_compiled);

// Untrusted environment/argv strings are accepted but ignored.
inline BuildProfile select_profile_no_override(const std::string& machine,
                                               const std::string& os_build,
                                               const std::string& darwin,
                                               const std::string& /*untrusted_override*/,
                                               bool experimental_compiled) {
  return select_profile(machine, os_build, darwin, experimental_compiled);
}

// Production H4 gate: only exact 24B156 profile is approved. Experimental
// authorization and 22G100 can never change this result.
bool production_h4_allowed(const BuildProfile& profile);

}  // namespace idroid::experimental::h4