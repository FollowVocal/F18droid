// SPDX-License-Identifier: GPL-3.0-or-later
//
// Mach trap 88 (`_exclaves_ctl_trap`) dispatcher.
//
// The selector numbers and argument tuples are the ones recovered from the
// D93 libsystem_kernel wrappers (FIX-07 G2 selector matrix). Only selectors
// whose contract is understood AND whose behaviour can be implemented without
// a Conclave execution backend are handled here; every other selector returns
// KERN_NOT_SUPPORTED (46) exactly like an unimplemented trap.
//
// Guest memory is accessed only through the GuestMemory callbacks, which the
// kernel supplies from its copyin/copyout helpers; every guest pointer is
// range-checked by those callbacks before use.
#pragma once

#include "runtime.h"

#include <cstdint>
#include <map>
#include <mutex>
#include <string>

namespace idroid::exclave_rt {

struct GuestMemory {
  void* ctx{};
  bool (*copy_in)(void* ctx, void* dst, uint64_t src, size_t n){};
  bool (*copy_out)(void* ctx, uint64_t dst, const void* src, size_t n){};
};

// kernel_return_t values used here (osfmk/mach/kern_return.h).
constexpr uint64_t kKernSuccess = 0;
constexpr uint64_t kKernInvalidArgument = 4;
constexpr uint64_t kKernFailure = 5;
constexpr uint64_t kKernNotSupported = 46;

// Selector values (trap x1), all high nibble: 0x0N000000.
constexpr uint64_t kSelEndpointCall = 0x01000000;
constexpr uint64_t kSelBoot = 0x05000000;
constexpr uint64_t kSelLaunchConclave = 0x06000000;
constexpr uint64_t kSelLookupService = 0x07000000;
constexpr uint64_t kSelNotificationCreate = 0x0e000000;

struct TrapStats {
  uint64_t calls{};
  uint64_t handled{};
  uint64_t invalid{};
  uint64_t failed{};
  uint64_t not_supported{};
  uint64_t looked_up_found{};
  uint64_t notifications_created{};
  uint64_t conclave_launch_failed{};
  uint64_t domains_created{};
  uint64_t domains_destroyed{};
};

struct TrapOutcome {
  uint64_t kr{kKernNotSupported};
  const char* note{"unsupported selector"};  // static string, for kernel logging
  // Guest-supplied lookup name (lookup_service / notification_create), kept so
  // the kernel log shows WHICH service was asked for. Empty otherwise.
  std::string detail;
};

class Trap88 {
 public:
  explicit Trap88(Runtime& runtime);
  ~Trap88();

  // Handles one guest call. a[0..7] are x0..x7 of the trap.
  TrapOutcome ctl(uint32_t pid, const uint64_t* a, const GuestMemory& mem);

  // Guest process exit: all handles owned by the pid's task are released.
  void pid_exit(uint32_t pid);

  // The pid's isolation domain handle and task (created on first use), for
  // in-process service providers registered by the kernel. Empty if none.
  Handle domain_for(uint32_t pid) const;
  Actor actor_for(uint32_t pid);
  TrapStats stats() const;

 private:
  struct PidState {
    Handle domain;
    Actor actor;
  };
  bool ensure_locked(uint32_t pid, PidState*& out, const GuestMemory& mem, uint64_t* kr);
  Trap88(const Trap88&) = delete;
  Trap88& operator=(const Trap88&) = delete;

  Runtime& rt_;
  mutable std::mutex mu_;
  std::map<uint32_t, PidState> pids_;
  TrapStats stats_{};
};

}  // namespace idroid::exclave_rt
