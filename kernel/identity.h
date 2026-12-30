// SPDX-License-Identifier: GPL-3.0-or-later

// Which iPhone the firmware in the root is for: what sysctl and the framebuffer report.
// fwprep writes it beside the IOKit registry (/System/Library/Caches/idroid/identity, lines
// of key=value) from the device tree and the root's SystemVersion.plist; a root without
// the file is the phone's (iPhone14,7 on iOS 27.2.1), as every root was before there was one.
//
// The OS version fields (os_build, os_version, os_release, kern_version) are the target
// firmware's compatibility metadata, not ikernel's own version. For a listed iOS 18.6.2 /
// 22G100 root fwprep writes them from the root's SystemVersion.plist and the verified
// firmware build config (whose kernel strings were read from that build's kernelcache);
// the defaults below stay the upstream iOS 27.2.1 values and the device identity fields
// (machine, board, target_type, hostname, panel) are never changed by that file.
#pragma once
#include <cstdint>

namespace idroid::identity {

struct Identity {
  char machine[32] = "iPhone14,7";      // hw.machine, hw.product
  char board[32] = "D27AP";             // hw.model, hw.target
  char target_type[32] = "D27";         // hw.targettype
  char hostname[32] = "iPhone";
  char os_build[32] = "24B156";         // kern.osversion
  char os_version[32] = "27.2.1";       // kern.osproductversion
  char os_release[32] = "27.2.0";       // kern.osrelease
  char kern_version[192] =
      "Darwin Kernel Version 27.2.0: Tue Oct 13 21:26:30 PDT 2026; root:xnu-13432.42.3~28/RELEASE_ARM64_T8110";
  uint32_t panel_width = 1170, panel_height = 2532, panel_ppi = 460;
};

// Optional phone display for this boot. The dimensions are backing pixels.
bool configure_display(const char* spec);
unsigned display_scale();

// Read once a process, from the root set at start.
const Identity& get();
// Resets the process-wide cache so host tests can switch path::set_root().
void reset_for_test();
// Whether the root is an iPhone's (the firmware iDroid was made for).
bool phone();
// Whether the root's system is iOS, as an iPhone's is: the same as phone().
bool ios();

}  // namespace idroid::identity
