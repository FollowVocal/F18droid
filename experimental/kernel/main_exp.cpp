// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 independent Experimental22G100 ikernel entry.
// Production kernel/main.cpp is reused unchanged under a renamed symbol; the
// wrapper only evaluates the experimental gate and logs a fail-closed decision.
#define main idroid_production_kernel_main
#include "../../kernel/main.cpp"
#undef main

#include <cstdio>
#include <string>

#include "runtime.hpp"

namespace {
std::string parent_dir(const std::string& path) {
  auto slash = path.find_last_of('/');
  if (slash == std::string::npos) return ".";
  if (slash == 0) return "/";
  return path.substr(0, slash);
}
}  // namespace

int main(int argc, char** argv) {
  std::string root;
  for (int i = 1; i + 1 < argc; ++i) {
    if (argv[i] && std::string(argv[i]) == "--root") {
      root = argv[i + 1];
      break;
    }
  }
  if (!root.empty()) {
    std::string home = parent_dir(root);
    auto decision = idroid::experimental::runtime::evaluate_boot(home, root, "/proc/self/exe");
    fprintf(stderr,
            "[r117.1.4][exp22g100] gate=%s runtime_auth=%s production_h4=%s manifest=%s token=%s reason=%s\n",
            decision.experimental_h4_allowed ? "OPEN" : "CLOSED",
            decision.runtime_authorization ? "true" : "false",
            decision.production_h4_allowed ? "true" : "false",
            decision.manifest_status.c_str(), decision.token_status.c_str(),
            decision.reason.c_str());
  }
  return idroid_production_kernel_main(argc, argv);
}