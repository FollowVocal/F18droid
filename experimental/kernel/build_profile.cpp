// SPDX-License-Identifier: GPL-3.0-or-later
#include "build_profile.hpp"

namespace idroid::experimental::h4 {

BuildProfile select_profile(const std::string& machine, const std::string& os_build,
                            const std::string& darwin, bool experimental_compiled) {
  BuildProfile p;
  p.machine = machine;
  p.os_build = os_build;
  p.darwin = darwin;
  if (machine != "iPhone14,7") return p;
  if (os_build == "24B156" && darwin == "24.5.0") {
    p.valid = true;
    p.identity = BuildIdentity::Production24B156;
    p.virtual_transport_parser_present = true;
    p.h4_runtime_supported = true;
    p.h4_production_approved = true;
    p.vendor_commands_complete = true;
    p.iokit_profile_verified = true;
    p.bluetooth_manager_verified = true;
    return p;
  }
  if (os_build == "22G100" && darwin == "24.6.0") {
    p.valid = true;
    p.virtual_transport_parser_present = true;
    p.h4_runtime_supported = false;
    p.h4_production_approved = false;
    p.vendor_commands_complete = false;
    p.iokit_profile_verified = false;
    p.bluetooth_manager_verified = false;
    if (experimental_compiled) {
      p.identity = BuildIdentity::Experimental22G100;
      p.h4_experimental_compiled = true;
    } else {
      p.identity = BuildIdentity::Production22G100;
    }
    return p;
  }
  return p;
}

bool production_h4_allowed(const BuildProfile& profile) {
  return profile.valid &&
         profile.identity == BuildIdentity::Production24B156 &&
         profile.h4_production_approved;
}

}  // namespace idroid::experimental::h4