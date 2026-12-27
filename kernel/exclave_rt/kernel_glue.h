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
// States reported by proc.cpp posix_spawn for every evaluated spawn.
//   NoAdesc      : posix_spawn called without a _posix_spawn_args_desc
//   NoRequest    : args desc present, desc[16]/[17] empty (no conclave_id)
//   Request      : valid conclave_id recorded (BindingState::Requested only)
//   InvalidSize  : conclave_id_size == 0 with non-null pointer, or > 128
//   NullPtr      : conclave_id_size > 0, conclave_id pointer NULL
//   Unreadable   : conclave_id pointer not readable in the guest address space
//   Setexec      : conclave_id with POSIX_SPAWN_SETEXEC (native: EINVAL)
enum ExclaveSpawnDiag : int {
  kSpawnDiagNoAdesc = 0,
  kSpawnDiagNoRequest = 1,
  kSpawnDiagRequest = 2,
  kSpawnDiagInvalidSize = 3,
  kSpawnDiagNullPtr = 4,
  kSpawnDiagUnreadable = 5,
  kSpawnDiagSetexec = 6,
};
const char* exclave_spawn_diag_name(int state);
// Called exactly once per posix_spawn (parent side for a new child, child side
// for SETEXEC). Records the request state for the final guest pid and emits
// positive diagnostics: interesting image paths and every non-empty request
// are logged, plus a periodic spawn summary counter.
void exclave_note_spawn(const char* path, int32_t pid, int state, uint64_t id_size, const char* conclave_id);
// FIX-08.20 (1268): after a recorded posix_spawn conclave_id request, resolve it
// against the static resource table and, when the resource exists, bind the
// task to the conclave (software model). Logs the outcome for the request only.
void exclave_resolve_spawn_binding(int32_t pid);

}  // namespace idroid
