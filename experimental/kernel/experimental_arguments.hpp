// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4C experimental argument whitelist. Never accepts env injection or
// bluetooth socket in Experimental22G100 mode. Production main.cpp parser is
// untouched; this wrapper validates and strips only --host-apk before delegating.
#pragma once
#include <string>
#include <vector>

namespace idroid::experimental::runtime {

struct ParsedArguments {
  bool ok = false;
  std::string error = "not_parsed";
  std::string root;
  std::string host_apk;
  std::vector<std::string> passthrough;  // argv[0], safe options, guest program + args
};

ParsedArguments validate_experimental_arguments(int argc, char** argv);

}  // namespace idroid::experimental::runtime