// SPDX-License-Identifier: GPL-3.0-or-later
//
// Mach trap 88 (`_exclaves_ctl_trap`) dispatcher.
//
// The selector numbers and argument tuples are the ones recovered from the
// D93 libsystem_kernel wrappers (FIX-07 G2 selector matrix). FIX-08.19 aligned
// the dispatch order and return codes with XNU xnu-11417.140.69
// (osfmk/kern/exclaves.c `_exclaves_ctl_trap`), which is the kernel version of
// D93 iOS 18.6.2:
//
//   1. flags (operation_and_flags & 0xffffff) != 0        -> KERN_INVALID_ARGUMENT
//   2. op == BOOT                                         -> operation_boot()
//   3. no attached conclave (task_get_conclave == NULL)   -> KERN_DENIED (53)
//   4. exclaves_boot_wait(EXCLAVECORE) unsupported        -> KERN_NOT_SUPPORTED (46)
//   5. bound task: exclaves_boot_wait(EXCLAVEKIT)         -> KERN_NOT_SUPPORTED (46)
//   6. per-op switch (launch / lookup / notification / endpoint_call / default)
//
// A Conclave is NOT created by LAUNCH_CONCLAVE: native binds the Conclave to a
// task at exec time (`task_add_conclave` from posix_spawn's conclave_id, with
// the CONCLAVEMANAGER resource coming from the xnuproxy static table) and
// LAUNCH_CONCLAVE only starts the already-bound object.
//
// FIX-08.20 fixes found by independent review:
//   * SERVICE resource ids (trap 88 r_id / endpoint_call identifier, bounded by
//     CONCLAVE_SERVICE_MAX = 192) are now a separate namespace from the
//     runtime's dynamic object handles (Handle::id). Ids are stable across
//     repeated lookups, never reused within a domain generation, and are
//     validated by endpoint_call without dropping the range check.
//   * A recorded posix_spawn conclave_id is NOT a successful bind. BindingState
//     distinguishes None / Requested / Invalid / Unresolved / Bound, and only
//     a real attach (resolve_spawn_binding -> exclaves_conclave_attach model)
//     reaches Bound. Production has an EMPTY static resource table (the D93
//     xnuproxy table contents are not known from local evidence; nothing is
//     invented), so production requests end in Unresolved and trap 88 gives
//     KERN_DENIED.
//   * A started conclave with no registered service reports KERN_NOT_FOUND and
//     the diagnostic note distinguishes "conclave not running (service not
//     ready)" from "no such service in conclave service list".
//   * Host tests use their own non-production static resources ("test.*") and
//     a software-only backend to exercise declaration -> binding -> launch ->
//     service ready -> lookup -> endpoint call -> revoke -> destroy.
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

// kernel_return_t values used here (osfmk/mach/kern_return.h, xnu-11417).
constexpr uint64_t kKernSuccess = 0;
constexpr uint64_t kKernInvalidAddress = 1;
constexpr uint64_t kKernInvalidArgument = 4;
constexpr uint64_t kKernFailure = 5;
constexpr uint64_t kKernInvalidCapability = 20;
constexpr uint64_t kKernNotSupported = 46;
constexpr uint64_t kKernDenied = 53;
constexpr uint64_t kKernNotFound = 56;

// Sizes from osfmk/kern/exclaves_resource.h, osfmk/mach/mach_param.h,
// osfmk/mach/exclaves.h and osfmk/mach/exclaves_l4.h (xnu-11417).
constexpr size_t kMaxConclaveName = 128;      // MAXCONCLAVENAME
constexpr uint64_t kConclaveServiceMax = 192; // CONCLAVE_SERVICE_MAX
constexpr size_t kResourceUserSize = 0x98;    // sizeof(struct exclaves_resource_user)
constexpr size_t kResourceTypeOffset = 0x80;
constexpr size_t kResourceIdOffset = 0x88;
constexpr size_t kResourcePortOffset = 0x90;
constexpr size_t kL4IpcBufferSize = 0x200;    // sizeof(Exclaves_L4_IpcBuffer_t)

// Selector values (trap x1), all high nibble: 0x0N000000.
constexpr uint64_t kSelEndpointCall = 0x01000000;
constexpr uint64_t kSelBoot = 0x05000000;
constexpr uint64_t kSelLaunchConclave = 0x06000000;
constexpr uint64_t kSelLookupService = 0x07000000;
constexpr uint64_t kSelNotificationCreate = 0x0e000000;

// State of the Task<->Conclave binding of one guest pid. A posix_spawn
// conclave_id is only a REQUEST until it has been resolved against the static
// resource table and attached to the task.
enum class BindingState : uint32_t {
  None = 0,        // no binding request seen for this pid
  Requested = 1,   // a syntactically valid conclave_id was recorded
  Invalid = 2,     // request present but malformed (empty, > 128, NUL, SETEXEC)
  Unresolved = 3,  // resolved against the static table: no such conclave resource
  Bound = 4,       // conclave attached to the pid's task (task_add_conclave model)
};
const char* binding_state_name(BindingState s);

// Full binding / readiness picture for diagnostics and tests.
struct BindingInfo {
  BindingState binding{BindingState::None};
  std::string requested_id;
  bool has_conclave{false};
  ConclaveState conclave_state{ConclaveState::Created};
  Error conclave_last_error{Error::Ok};
  bool conclave_running{false};
  size_t active_services{};
  bool backend_available{false};   // Conclave execution backend installed
  bool exclavecore_booted{false};
  bool exclavekit_booted{false};
};

struct TrapStats {
  uint64_t calls{};
  uint64_t handled{};
  uint64_t invalid{};
  uint64_t failed{};
  uint64_t denied{};
  uint64_t not_found{};
  uint64_t not_supported{};
  uint64_t looked_up_found{};
  uint64_t conclaves_attached{};
  uint64_t conclave_launched{};
  uint64_t conclave_launch_failed{};
  uint64_t endpoint_calls{};
  uint64_t endpoint_replies{};
  uint64_t spawn_conclave_requests{};
  uint64_t spawn_conclave_invalid{};
  uint64_t spawn_conclave_unresolved{};
  uint64_t bindings_resolved{};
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

  // --- native Task/Conclave binding -----------------------------------------
  // Model of exclaves_conclave_attach(): bind an existing, not yet attached
  // Conclave resource (owned by the pid's task, state Created) to the pid's
  // task. Returns KERN_SUCCESS or KERN_INVALID_ARGUMENT (the conclave is
  // already bound, belongs to another task, or is not in Created state).
  uint64_t attach_conclave(uint32_t pid, Handle conclave);
  // Attached Conclave of the pid's task (empty Handle when unbound).
  Handle conclave_for(uint32_t pid) const;

  // Diagnostics for posix_spawn's _posix_spawn_args_desc[16]/[17]
  // (conclave_id_size/conclave_id, kern_exec.c task_add_conclave). Records the
  // REQUEST only (BindingState::Requested or Invalid); it never binds.
  void note_spawn_conclave(uint32_t pid, std::string_view id);
  // Marks the request as malformed (size out of range, unreadable, SETEXEC).
  void note_spawn_invalid(uint32_t pid, std::string_view id);
  std::string requested_conclave_id(uint32_t pid) const;
  // Resolves the recorded request against the runtime's static resource table
  // and, when the resource exists, creates the bound Conclave and attaches it
  // to the pid's task (native task_add_conclave). Returns:
  //   KERN_SUCCESS          -> BindingState::Bound
  //   KERN_NOT_FOUND (56)   -> BindingState::Unresolved (no such resource)
  //   KERN_INVALID_ARGUMENT -> malformed request / conflicting binding
  //   KERN_FAILURE          -> runtime allocation/attach failure
  uint64_t resolve_spawn_binding(uint32_t pid);
  BindingInfo binding_info(uint32_t pid) const;

  // Model of the exclaves_boot_wait() gates. Production never calls this:
  // this kernel reports kern.exclaves_status = 0xFF (NOT_SUPPORTED), which is
  // why every operation that passes the conclave gate stops with
  // KERN_NOT_SUPPORTED. Tests use it to exercise the post-boot contract.
  void set_exclave_boot_state(bool exclavecore_booted, bool exclavekit_booted);

  // The pid's isolation domain handle and task (created on first use), for
  // in-process service providers registered by the kernel. Empty if none.
  Handle domain_for(uint32_t pid) const;
  Actor actor_for(uint32_t pid);
  // The pid's isolation domain/task, created on first use (idempotent).
  Actor ensure_actor(uint32_t pid);
  TrapStats stats() const;

 private:
  struct PidState {
    Handle domain;
    Actor actor;
    Handle conclave;  // attached Conclave (native task->conclave); zero = unbound
  };
  struct SpawnRequest {
    BindingState state{BindingState::None};
    std::string id;
  };
  PidState* find_locked(uint32_t pid);
  bool ensure_locked(uint32_t pid, PidState*& out, uint64_t* kr);
  uint64_t attach_locked(PidState& st, Handle conclave);
  Trap88(const Trap88&) = delete;
  Trap88& operator=(const Trap88&) = delete;

  Runtime& rt_;
  mutable std::mutex mu_;
  std::map<uint32_t, PidState> pids_;
  std::map<uint32_t, SpawnRequest> spawn_requests_;
  bool core_booted_{false};
  bool kit_booted_{false};
  TrapStats stats_{};
};

}  // namespace idroid::exclave_rt