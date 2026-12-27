// SPDX-License-Identifier: GPL-3.0-or-later
#include "trap88.h"

#include <cstring>
#include <string_view>

namespace idroid::exclave_rt {
namespace {
constexpr uint32_t kOpEndpointCall = 1;
constexpr uint32_t kOpBoot = 5;
constexpr uint32_t kOpLaunchConclave = 6;
constexpr uint32_t kOpLookupServices = 7;
constexpr uint32_t kOpNotificationResourceLookup = 14;

constexpr uint32_t kFlagsMask = 0xffffffu;

// Native strnlen(name, 128) == 128 check: the name must be NUL terminated
// inside the 128-byte r_name field. An empty name is accepted by XNU (it then
// simply fails the service/notification lookup).
bool read_c_name(const uint8_t* buf, size_t max, std::string_view* out) {
  const void* nul = std::memchr(buf, 0, max);
  if (!nul) return false;
  const size_t len = static_cast<size_t>(static_cast<const uint8_t*>(nul) - buf);
  *out = std::string_view(reinterpret_cast<const char*>(buf), len);
  return true;
}

void put_u32(uint8_t* p, uint32_t v) { std::memcpy(p, &v, sizeof v); }
void put_u64(uint8_t* p, uint64_t v) { std::memcpy(p, &v, sizeof v); }
}  // namespace

Trap88::Trap88(Runtime& runtime) : rt_(runtime) {}
Trap88::~Trap88() = default;

Trap88::PidState* Trap88::find_locked(uint32_t pid) {
  auto it = pids_.find(pid);
  return it == pids_.end() ? nullptr : &it->second;
}

bool Trap88::ensure_locked(uint32_t pid, PidState*& out, const GuestMemory&, uint64_t* kr) {
  if (PidState* st = find_locked(pid)) {
    out = st;
    return true;
  }
  auto dom = rt_.create_domain();
  if (!dom) {
    *kr = kKernFailure;
    return false;
  }
  auto task = rt_.create_task(dom.value);
  if (!task) {
    rt_.destroy_domain(dom.value);
    *kr = kKernFailure;
    return false;
  }
  stats_.domains_created++;
  auto [ins, _] = pids_.emplace(pid, PidState{dom.value, task.value, Handle{}});
  out = &ins->second;
  return true;
}

Handle Trap88::domain_for(uint32_t pid) const {
  std::lock_guard lock(mu_);
  auto it = pids_.find(pid);
  return it == pids_.end() ? Handle{} : it->second.domain;
}

Actor Trap88::actor_for(uint32_t pid) {
  std::lock_guard lock(mu_);
  auto it = pids_.find(pid);
  if (it == pids_.end()) return {};
  return it->second.actor;
}

Actor Trap88::ensure_actor(uint32_t pid) {
  std::lock_guard lock(mu_);
  PidState* st = nullptr;
  uint64_t kr = kKernFailure;
  GuestMemory none{};
  if (!ensure_locked(pid, st, none, &kr)) return {};
  return st->actor;
}

TrapStats Trap88::stats() const {
  std::lock_guard lock(mu_);
  return stats_;
}

void Trap88::set_exclave_boot_state(bool exclavecore_booted, bool exclavekit_booted) {
  std::lock_guard lock(mu_);
  core_booted_ = exclavecore_booted;
  kit_booted_ = exclavekit_booted;
}

uint64_t Trap88::attach_conclave(uint32_t pid, Handle conclave) {
  std::lock_guard lock(mu_);
  GuestMemory none{};
  PidState* st = nullptr;
  uint64_t kr = kKernFailure;
  if (!ensure_locked(pid, st, none, &kr)) return kr;
  // Native exclaves_conclave_attach: a resource whose c_state is not NONE is
  // rejected with KERN_INVALID_ARGUMENT; a task owns at most one conclave.
  if (st->conclave) return kKernInvalidArgument;
  auto info = rt_.conclave_info(st->actor, conclave);
  if (!info) return kKernInvalidArgument;
  if (info.value.owner != st->actor.task) return kKernInvalidArgument;
  if (info.value.state != ConclaveState::Created) return kKernInvalidArgument;
  st->conclave = conclave;
  stats_.conclaves_attached++;
  return kKernSuccess;
}

Handle Trap88::conclave_for(uint32_t pid) const {
  std::lock_guard lock(mu_);
  auto it = pids_.find(pid);
  return it == pids_.end() ? Handle{} : it->second.conclave;
}

void Trap88::note_spawn_conclave(uint32_t pid, std::string_view id) {
  std::lock_guard lock(mu_);
  const size_t cap = kMaxConclaveName - 1;
  const size_t n = id.size() < cap ? id.size() : cap;
  spawn_conclave_ids_[pid] = std::string(id.substr(0, n));
  stats_.spawn_conclave_requests++;
}

std::string Trap88::requested_conclave_id(uint32_t pid) const {
  std::lock_guard lock(mu_);
  auto it = spawn_conclave_ids_.find(pid);
  return it == spawn_conclave_ids_.end() ? std::string() : it->second;
}

void Trap88::pid_exit(uint32_t pid) {
  PidState st;
  {
    std::lock_guard lock(mu_);
    spawn_conclave_ids_.erase(pid);
    auto it = pids_.find(pid);
    if (it == pids_.end()) return;
    st = it->second;
    pids_.erase(it);
    stats_.domains_destroyed++;
  }
  rt_.exit_task(st.actor);
  rt_.destroy_domain(st.domain);
}

TrapOutcome Trap88::ctl(uint32_t pid, const uint64_t* a, const GuestMemory& mem) {
  std::lock_guard lock(mu_);
  stats_.calls++;
  const uint32_t op_and_flags = static_cast<uint32_t>(a[1]);
  const uint32_t op = op_and_flags >> 24;
  auto reject = [&](uint64_t kr, const char* note) -> TrapOutcome {
    if (kr == kKernInvalidArgument || kr == kKernInvalidCapability) stats_.invalid++;
    else if (kr == kKernNotSupported) stats_.not_supported++;
    else if (kr == kKernDenied) stats_.denied++;
    else if (kr == kKernNotFound) stats_.not_found++;
    else stats_.failed++;
    return TrapOutcome{kr, note, {}};
  };

  // 1. EXCLAVES_CTL_FLAGS(operation_and_flags) != 0 -> KERN_INVALID_ARGUMENT.
  if ((op_and_flags & kFlagsMask) != 0)
    return reject(kKernInvalidArgument, "trap88: non-zero operation flags");

  // 2. BOOT is handled before the conclave gate (operation_boot).
  if (op == kOpBoot) {
    if (a[0] != 0) return reject(kKernInvalidCapability, "boot: name must be MACH_PORT_NULL");
    // operation_boot() additionally requires EXCLAVES_PRIV_BOOT and calls
    // exclaves_boot(stage); this kernel has no ExclaveCore/SPTM boot path.
    return reject(kKernNotSupported, "boot: no ExclaveCore/SPTM boot path");
  }

  // 3. Conclave gate: task_get_conclave(task) == NULL and no KERNEL_DOMAIN
  //    privilege (this kernel never grants EXCLAVES_PRIV_KERNEL_DOMAIN and
  //    kern.exclaves_relaxed_requirements is a release value of 0) -> DENIED.
  PidState* st = find_locked(pid);
  if (!st || !st->conclave) {
    return reject(kKernDenied,
                  "trap88: task has no attached conclave (no posix_spawn conclave_id bind)");
  }

  // 4. exclaves_boot_wait(EXCLAVECORE): unsupported on this platform.
  if (!core_booted_)
    return reject(kKernNotSupported, "exclaves_boot_wait(EXCLAVECORE): not supported");

  // 5. Bound task: exclaves_boot_wait(EXCLAVEKIT) before the op switch.
  if (!kit_booted_)
    return reject(kKernNotSupported, "exclaves_boot_wait(EXCLAVEKIT): not supported");

  switch (op) {
    case kOpLaunchConclave: {
      // Native: name must be MACH_PORT_NULL; identifier/buffer/size are
      // reserved and not inspected. Launch starts the ALREADY BOUND conclave
      // (task_launch_conclave -> exclaves_conclave_launch); it never creates
      // or destroys a conclave.
      if (a[0] != 0) return reject(kKernInvalidCapability, "launch_conclave: name must be MACH_PORT_NULL");
      if (!rt_.has_conclave_backend()) {
        // Not a native return value: native would hand the launch to xnuproxy
        // and start ExclaveKit. Without a backend the object is left in its
        // attached/Created state unchanged and the caller gets NOT_SUPPORTED.
        stats_.conclave_launch_failed++;
        return reject(kKernNotSupported, "launch_conclave: no conclave execution backend");
      }
      const Error rc = rt_.conclave_start(st->actor, st->conclave);
      if (rc == Error::Ok) {
        stats_.conclave_launched++;
        stats_.handled++;
        return TrapOutcome{kKernSuccess, "launch_conclave: conclave started", {}};
      }
      stats_.conclave_launch_failed++;
      if (rc == Error::Unsupported) return reject(kKernNotSupported, "launch_conclave: start unsupported");
      return reject(kKernFailure, "launch_conclave: conclave start rejected");
    }
    case kOpLookupServices: {
      // Native: name must be MACH_PORT_NULL; only a single
      // struct exclaves_resource_user (0x98) is accepted; identifier, size2,
      // offset and status are not inspected. r_name must be NUL terminated
      // inside 128 bytes. Result: r_id at +0x88, r_port = MACH_PORT_NULL at
      // +0x90. Miss -> KERN_NOT_FOUND (56); copyout failure ->
      // KERN_INVALID_ADDRESS (1).
      if (a[0] != 0) return reject(kKernInvalidCapability, "lookup_service: name must be MACH_PORT_NULL");
      if (a[3] == 0 || a[4] != kResourceUserSize)
        return reject(kKernInvalidArgument, "lookup_service: invalid buffer/size");
      if (!mem.copy_in || !mem.copy_out)
        return reject(kKernInvalidArgument, "lookup_service: no guest memory accessors");
      uint8_t buf[kResourceUserSize];
      if (!mem.copy_in(mem.ctx, buf, a[3], sizeof buf))
        return reject(kKernInvalidArgument, "lookup_service: buffer not readable");
      std::string_view name;
      if (!read_c_name(buf, kMaxConclaveName, &name))
        return reject(kKernInvalidArgument, "lookup_service: name is not NUL terminated");
      // Services are visible only when they belong to the task's attached
      // conclave (native: the conclave's c_service_bitmap).
      bool found = false;
      uint64_t id = 0;
      auto ref = rt_.service_lookup(st->actor, name, rights::kSend);
      if (ref) {
        auto svc = rt_.service_info(st->actor, ref.value);
        if (svc && svc.value.active && svc.value.conclave == st->conclave) {
          found = true;
          // Native returns the SERVICE resource id (stable across lookups),
          // not the per-lookup reference handle.
          id = svc.value.id.id;
        }
        rt_.service_release(st->actor, ref.value);
      }
      if (!found) {
        TrapOutcome o = reject(kKernNotFound, "lookup_service: no such service in conclave");
        o.detail.assign(name.data(), name.size());
        return o;
      }
      put_u64(buf + kResourceIdOffset, id);
      put_u32(buf + kResourcePortOffset, 0);  // MACH_PORT_NULL
      if (!mem.copy_out(mem.ctx, a[3], buf, sizeof buf))
        return reject(kKernInvalidAddress, "lookup_service: buffer not writable");
      stats_.looked_up_found++;
      stats_.handled++;
      return TrapOutcome{kKernSuccess, "lookup_service: found", std::string(name)};
    }
    case kOpNotificationResourceLookup: {
      // Native: NOTIFICATION_RESOURCE_LOOKUP does not check a[0]; it requires
      // size 0x98 and a NUL-terminated name, creates the notification resource
      // in the conclave domain and returns r_type/r_id plus a freshly minted
      // Mach port name in r_port. This kernel cannot mint Mach ports for
      // exclaves resources, so the lookup fails honestly instead of writing a
      // non-port id into r_port.
      if (a[3] == 0 || a[4] != kResourceUserSize)
        return reject(kKernInvalidArgument, "notification_lookup: invalid buffer/size");
      if (!mem.copy_in)
        return reject(kKernInvalidArgument, "notification_lookup: no guest memory accessors");
      uint8_t buf[kResourceUserSize];
      if (!mem.copy_in(mem.ctx, buf, a[3], sizeof buf))
        return reject(kKernInvalidArgument, "notification_lookup: buffer not readable");
      std::string_view name;
      if (!read_c_name(buf, kMaxConclaveName, &name))
        return reject(kKernInvalidArgument, "notification_lookup: name is not NUL terminated");
      return reject(kKernNotSupported, "notification_lookup: Mach port creation not implemented");
    }
    case kOpEndpointCall: {
      // Native: name must be MACH_PORT_NULL; buffer non-null and size 0x200;
      // identifier < CONCLAVE_SERVICE_MAX and present in the conclave's
      // service bitmap (else KERN_INVALID_ARGUMENT); then the L4 IPC buffer is
      // copied in and sent to the service endpoint through xnuproxy.
      if (a[0] != 0) return reject(kKernInvalidCapability, "endpoint_call: name must be MACH_PORT_NULL");
      if (a[3] == 0 || a[4] != kL4IpcBufferSize)
        return reject(kKernInvalidArgument, "endpoint_call: invalid buffer/size");
      if (a[2] >= kConclaveServiceMax)
        return reject(kKernInvalidArgument, "endpoint_call: identifier out of range");
      if (!mem.copy_in) return reject(kKernInvalidArgument, "endpoint_call: no guest memory accessors");
      uint8_t buf[kL4IpcBufferSize];
      if (!mem.copy_in(mem.ctx, buf, a[3], sizeof buf))
        return reject(kKernInvalidArgument, "endpoint_call: buffer not readable");
      bool has_service = false;
      auto svc = rt_.service_info(st->actor, Handle{a[2], st->domain.gen});
      if (svc && svc.value.active && svc.value.conclave == st->conclave) has_service = true;
      if (!has_service)
        return reject(kKernInvalidArgument, "endpoint_call: service id not in conclave service list");
      stats_.endpoint_calls++;
      return reject(kKernNotSupported, "endpoint_call: Tightbeam/xnuproxy transport not implemented");
    }
    default:
      // Native switch default: KERN_INVALID_ARGUMENT.
      return reject(kKernInvalidArgument, "unsupported operation");
  }
}

}  // namespace idroid::exclave_rt