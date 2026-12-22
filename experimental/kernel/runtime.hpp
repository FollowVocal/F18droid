// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 experimental kernel runtime evaluation. Never opens H4 hardware.
#pragma once
#include <string>

namespace idroid::experimental::runtime {

struct BootEvaluation {
  bool runtime_authorization = false;
  bool experimental_h4_allowed = false;
  bool production_h4_allowed = false;
  bool manifest_valid = false;
  bool kernel_hash_match = false;
  std::string reason;
  std::string profile_identity;
  std::string manifest_status;
  std::string token_status;
};

BootEvaluation evaluate_boot(const std::string& home_dir, const std::string& root_dir,
                             const std::string& self_exe_path);

}  // namespace idroid::experimental::runtime