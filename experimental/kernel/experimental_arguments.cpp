// SPDX-License-Identifier: GPL-3.0-or-later
#include "experimental_arguments.hpp"

namespace idroid::experimental::runtime {
namespace {
bool is_value_option(const std::string& s) {
  return s == "--root" || s == "--host-apk" || s == "--battery-socket" ||
         s == "--torch-socket" || s == "--wifi-socket" || s == "--panel-port" ||
         s == "--phone-display" || s == "--panel" || s == "--touch-rotate" ||
         s == "--refresh" || s == "--gpu" || s == "--gpu-not" || s == "--gpu-only" ||
         s == "--scratch" || s == "--log";
}

// R117.1.4G: the only --system-env values the Experimental Guest may receive
// are the fixed Core Animation / RenderBox GPU flags emitted by Gpu.start().
// Production main.cpp receives them unchanged; arbitrary environment injection
// (including -e / --guest-env and unknown --system-env values) stays rejected.
bool approved_gpu_system_env(const std::string& s, int* slot) {
  static const char* const kApproved[] = {
      "CA_DISABLE_PRECOMPILED_PIPELINES=1",
      "CA_DISABLE_COMPRESSED_CG_IMAGES=1",
      "RB_DISABLE_GPU=1",
      "CA_DISABLE_COMPUTE_BLUR=1",
      "CA_DISABLE_BACKDROP_COMPUTE=1",
  };
  for (int i = 0; i < 5; ++i) {
    if (s == kApproved[i]) {
      if (slot) *slot = i;
      return true;
    }
  }
  return false;
}
}  // namespace

ParsedArguments validate_experimental_arguments(int argc, char** argv) {
  ParsedArguments out;
  if (argc < 1 || !argv) { out.error = "argv_missing"; return out; }
  out.passthrough.emplace_back(argv[0]);
  int roots = 0, host = 0;
  bool seen_system_env[5] = {false, false, false, false, false};
  int i = 1;
  while (i < argc) {
    std::string a = argv[i] ? argv[i] : "";
    if (a.empty() || a[0] != '-') break;
    if (a == "--system-env") {
      if (i + 1 >= argc || !argv[i + 1]) {
        out.error = "missing_value:" + a;
        return out;
      }
      std::string v = argv[i + 1];
      int slot = -1;
      if (!approved_gpu_system_env(v, &slot)) {
        out.error = "forbidden_argument:--system-env";
        return out;
      }
      if (seen_system_env[slot]) {
        out.error = "duplicate_system_env";
        return out;
      }
      seen_system_env[slot] = true;
      out.passthrough.push_back(a);
      out.passthrough.push_back(v);
      i += 2;
      continue;
    }
    if (a == "-e" || a == "--guest-env" ||
        a == "--bluetooth-socket" || a == "--probe" || a == "--probe-after" ||
        a == "--poke" || a == "--pid") {
      out.error = "forbidden_argument:" + a;
      return out;
    }
    if (!is_value_option(a)) {
      out.error = "unapproved_argument:" + a;
      return out;
    }
    if (i + 1 >= argc || !argv[i + 1]) {
      out.error = "missing_value:" + a;
      return out;
    }
    std::string v = argv[i + 1];
    if (a == "--root") {
      ++roots;
      if (roots != 1) { out.error = "duplicate_root"; return out; }
      if (v.empty() || v[0] != '/' || v.find("..") != std::string::npos) {
        out.error = "invalid_root";
        return out;
      }
      out.root = v;
      out.passthrough.push_back(a);
      out.passthrough.push_back(v);
    } else if (a == "--host-apk") {
      ++host;
      if (host != 1) { out.error = "duplicate_host_apk"; return out; }
      if (v.empty() || v[0] != '/' || v.find("..") != std::string::npos) {
        out.error = "invalid_host_apk";
        return out;
      }
      out.host_apk = v;
      // stripped before production main; production does not understand it.
    } else {
      out.passthrough.push_back(a);
      out.passthrough.push_back(v);
    }
    i += 2;
  }
  if (roots != 1) { out.error = "exactly_one_root_required"; return out; }
  if (host != 1) { out.error = "exactly_one_host_apk_required"; return out; }
  if (i >= argc) { out.error = "missing_guest_program"; return out; }
  for (; i < argc; ++i)
    out.passthrough.emplace_back(argv[i] ? argv[i] : "");
  out.ok = true;
  out.error.clear();
  return out;
}

}  // namespace idroid::experimental::runtime