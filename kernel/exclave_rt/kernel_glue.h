// SPDX-License-Identifier: GPL-3.0-or-later
// ikernel glue for the Exclave software compatibility runtime: owns the
// process-wide Runtime/Trap88 instances and supplies the kernel's guest memory
// accessors and pid.
#pragma once

#include <cstdint>

namespace idroid {

// Mach trap 88 entry. `a` points to x0..x8 of the guest trap frame.
uint64_t exclave_ctl_trap(const uint64_t* a, int32_t pid);
// Guest process exit: releases every runtime object owned by that pid.
void exclave_pid_exit(int32_t pid);

}  // namespace idroid
