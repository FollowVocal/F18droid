// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 experimental manifest parser/binding checks.
#pragma once
#include <string>

namespace idroid::experimental::manifest {

struct BuildManifest {
  bool experimental = false;
  std::string target_machine;
  std::string target_os_build;
  std::string target_darwin;
  std::string kernel_sha256;
  std::string host_sha256;
  bool production_h4_gate = true;
  bool experimental_h4_default = true;
  bool token_required = false;
};

struct ManifestParseResult {
  bool ok = false;
  std::string detail;
  BuildManifest manifest;
};

ManifestParseResult parse_manifest(const std::string& json);
bool verify_kernel_manifest(const BuildManifest& m, const std::string& actual_kernel_sha256);
bool verify_manifest_binding(const BuildManifest& m, const std::string& actual_kernel_sha256,
                             const std::string& actual_host_sha256);

}  // namespace idroid::experimental::manifest