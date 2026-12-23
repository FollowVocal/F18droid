// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4C independent Experimental22G100 ikernel entry.
// Production kernel/main.cpp is reused unchanged under a renamed symbol. This
// wrapper validates strict args and the experimental state machine before
// delegating; any validation failure returns without executing production main.
#define main idroid_production_kernel_main
#include "../../kernel/main.cpp"
#undef main

#include <cstdio>
#include <string>
#include <vector>

#include "experimental_arguments.hpp"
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
  using namespace idroid::experimental;
  runtime::ParsedArguments parsed = runtime::validate_experimental_arguments(argc, argv);
  if (!parsed.ok) {
    fprintf(stderr, "[r117.1.4c][exp22g100] state=FAIL_CLOSED reason=args:%s\n",
            parsed.error.c_str());
    return 125;  // never execute Guest launchd / Panel IPC / Transport
  }
  std::string home = parent_dir(parsed.root);
  runtime::BootEvaluation d = runtime::evaluate_boot(home, parsed.root, "/proc/self/exe",
                                                     parsed.host_apk);
  fprintf(stderr,
          "[r117.1.4c][exp22g100] state=%s kernel_validated=%s guest_boot_allowed=%s "
          "runtime_auth=%s h4=%s transport=%s production_h4=%s manifest=%s identity=%s "
          "generation=%llu token=%s reason=%s\n",
          d.state.c_str(), d.kernel_validated ? "true" : "false",
          d.guest_boot_allowed ? "true" : "false",
          d.runtime_authorization ? "true" : "false",
          d.experimental_h4_allowed ? "true" : "false",
          d.transport_enabled ? "true" : "false",
          d.production_h4_allowed ? "true" : "false",
          d.manifest_status.c_str(), d.guest_identity_status.c_str(),
          static_cast<unsigned long long>(d.generation), d.token_status.c_str(),
          d.reason.c_str());
  if (!d.runtime_authorization || !d.guest_boot_allowed) {
    return 124;  // identity/manifest/generation failure: no Guest execution
  }
  // H4 may remain unauthorized while the validated kernel boots a restricted
  // Guest. Params are fixed/whitelisted; production main receives sanitized argv.
  std::vector<char*> av;
  av.reserve(parsed.passthrough.size() + 1);
  for (auto& s : parsed.passthrough) av.push_back(const_cast<char*>(s.c_str()));
  av.push_back(nullptr);
  return idroid_production_kernel_main(static_cast<int>(parsed.passthrough.size()), av.data());
}