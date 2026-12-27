// SPDX-License-Identifier: GPL-3.0-or-later
#include "trap88.h"

#include <cstring>
#include <span>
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

// A conclave_id (kern_exec.c) is accepted only when
// 0 < conclave_id_size <= MAXCONCLAVENAME (128) and the bytes form a non-empty
// C string inside that bound.
bool valid_conclave_id(std::string_view id) {
  if (id.empty() || id.size() > kMaxConclaveName) return false;
  for (char c : id)
    if (c == '\0') return false;
  return true;
}

std::string cap_conclave_id(std::string_view id) {
  const size_t cap = kMaxConclaveName - 1;
  return std::string(id.substr(0, id.size() < cap ? id.size() : cap));
}

void put_u32(uint8_t* p, uint32_t v) { std::memcpy(p, &v, sizeof v); }
void put_u64(uint8_t* p, uint64_t v) { std::memcpy(p, &v, sizeof v); }

uint64_t kernel_error_for(Error e) {
  switch (e) {
    case Error::Ok: return kKernSuccess;
    case Error::InvalidArgument: return kKernInvalidArgument;
    case Error::NotFound: return kKernNotFound;
    case Error::PermissionDenied: return kKernDenied;
    case Error::Unsupported: return kKernNotSupported;
    case Error::Exited:
    case Error::Closed:
    case Error::Timeout: return kKernFailure;
    default: return kKernFailure;
  }
}
}  // namespace

const char* binding_state_name(BindingState s) {
  switch (s) {
    case BindingState::None: return "none";
    case BindingState::Requested: return "requested";
    case BindingState::Invalid: return "invalid";
    case BindingState::Unresolved: return "unresolved";
    case BindingState::Bound: return "bound";
  }
  return "unknown";
}

Trap88::Trap88(Runtime& runtime) : rt_(runtime) {}
Trap88::~Trap88() = default;

Trap88::PidState* Trap88::find_locked(uint32_t pid) {
  auto it = pids_.find(pid);
  return it == pids_.end() ? nullptr : &it->second;
}

bool Trap88::ensure_locked(uint32_t pid, PidState*& out, uint64_t* kr) {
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
  if (!ensure_locked(pid, st, &kr)) return {};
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

uint64_t Trap88::attach_locked(PidState& st, Handle conclave) {
  // Native exclaves_conclave_attach: a resource whose state is not Created is
  // rejected with KERN_INVALID_ARGUMENT; a task owns at most one conclave.
  if (st.conclave) return kKernInvalidArgument;
  auto info = rt_.conclave_info(st.actor, conclave);
  if (!info) return kKernInvalidArgument;
  if (info.value.owner != st.actor.task) return kKernInvalidArgument;
  if (info.value.state != ConclaveState::Created) return kKernInvalidArgument;
  st.conclave = conclave;
  stats_.conclaves_attached++;
  return kKernSuccess;
}

uint64_t Trap88::attach_conclave(uint32_t pid, Handle conclave) {
  std::lock_guard lock(mu_);
  PidState* st = nullptr;
  uint64_t kr = kKernFailure;
  if (!ensure_locked(pid, st, &kr)) return kr;
  const uint64_t out = attach_locked(*st, conclave);
  if (out == kKernSuccess) {
    if (auto it = spawn_requests_.find(pid); it != spawn_requests_.end())
      it->second.state = BindingState::Bound;
  }
  return out;
}

Handle Trap88::conclave_for(uint32_t pid) const {
  std::lock_guard lock(mu_);
  auto it = pids_.find(pid);
  return it == pids_.end() ? Handle{} : it->second.conclave;
}

void Trap88::note_spawn_conclave(uint32_t pid, std::string_view id) {
  std::lock_guard lock(mu_);
  auto& req = spawn_requests_[pid];
  req.id = cap_conclave_id(id);
  if (req.state == BindingState::Bound) return;  // never downgrade a real binding
  if (valid_conclave_id(id)) {
    req.state = BindingState::Requested;
    stats_.spawn_conclave_requests++;
  } else {
    req.state = BindingState::Invalid;
    stats_.spawn_conclave_invalid++;
  }
}

void Trap88::note_spawn_invalid(uint32_t pid, std::string_view id) {
  std::lock_guard lock(mu_);
  auto& req = spawn_requests_[pid];
  req.id = cap_conclave_id(id);
  if (req.state == BindingState::Bound) return;
  req.state = BindingState::Invalid;
  stats_.spawn_conclave_invalid++;
}

std::string Trap88::requested_conclave_id(uint32_t pid) const {
  std::lock_guard lock(mu_);
  auto it = spawn_requests_.find(pid);
  return it == spawn_requests_.end() ? std::string() : it->second.id;
}

uint64_t Trap88::resolve_spawn_binding(uint32_t pid) {
  std::lock_guard lock(mu_);
  auto it = spawn_requests_.find(pid);
  if (it == spawn_requests_.end()) return kKernInvalidArgument;
  auto& req = it->second;
  if (req.state == BindingState::None || req.state == BindingState::Invalid)
    return kKernInvalidArgument;
  if (req.state == BindingState::Bound) return kKernSuccess;
  // A recorded request is NOT a binding: resolve the name against the static
  // resource table (xnuproxy CONCLAVEMANAGER resources). Production installs no
  // entries, so the request stays Unresolved and the task stays conclave-less.
  if (!rt_.has_static_conclave(req.id)) {
    req.state = BindingState::Unresolved;
    stats_.spawn_conclave_unresolved++;
    return kKernNotFound;
  }
  PidState* st = nullptr;
  uint64_t kr = kKernFailure;
  if (!ensure_locked(pid, st, &kr)) return kr;
  if (st->conclave) {
    // Already bound through the direct attach API.
    req.state = BindingState::Bound;
    return kKernSuccess;
  }
  auto conc = rt_.conclave_create_from_static(st->actor, req.id);
  if (!conc) {
    req.state = BindingState::Unresolved;
    stats_.spawn_conclave_unresolved++;
    return kKernFailure;
  }
  const uint64_t attach = attach_locked(*st, conc.value);
  if (attach != kKernSuccess) {
    rt_.conclave_destroy(st->actor, conc.value);
    return attach;
  }
  req.state = BindingState::Bound;
  stats_.bindings_resolved++;
  return kKernSuccess;
}

BindingInfo Trap88::binding_info(uint32_t pid) const {
  std::lock_guard lock(mu_);
  BindingInfo info;
  if (auto it = spawn_requests_.find(pid); it != spawn_requests_.end()) {
    info.binding = it->second.state;
    info.requested_id = it->second.id;
  }
  if (auto it = pids_.find(pid); it != pids_.end() && it->second.conclave) {
    info.has_conclave = true;
    info.binding = BindingState::Bound;
    auto ci = rt_.conclave_info(it->second.actor, it->second.conclave);
    if (ci) {
      info.conclave_state = ci.value.state;
      info.conclave_last_error = ci.value.last_error;
      info.conclave_running = ci.value.state == ConclaveState::Running;
      info.active_services = ci.value.services;
    }
  }
  info.backend_available = rt_.has_conclave_backend();
  info.exclavecore_booted = core_booted_;
  info.exclavekit_booted = kit_booted_;
  return info;
}

void Trap88::pid_exit(uint32_t pid) {
  PidState st;
  {
    std::lock_guard lock(mu_);
    spawn_requests_.erase(pid);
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
      if (rc == Error::Exhausted)
        return reject(kKernFailure, "launch_conclave: service resource ids exhausted");
      return reject(kKernFailure, "launch_conclave: conclave start rejected");
    }
    case kOpLookupServices: {
      // Native: name must be MACH_PORT_NULL; only a single
      // struct exclaves_resource_user (0x98) is accepted; identifier, size2,
      // offset and status are not inspected. r_name must be NUL terminated
      // inside 128 bytes. Result: r_id at +0x88 is the SERVICE resource id
      // (bounded by CONCLAVE_SERVICE_MAX = 192), r_port = MACH_PORT_NULL at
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
      // conclave and are active (native: the conclave's c_service_bitmap with
      // the service connected).
      bool found = false;
      uint64_t id = 0;
      const char* miss_note = "lookup_service: no such service in conclave service list";
      auto svc = rt_.service_find_by_name(st->actor, name);
      if (svc && svc.value.conclave == st->conclave) {
        if (svc.value.active) {
          found = true;
          // The SERVICE resource id, stable across lookups; never a dynamic
          // runtime handle and never a per-lookup reference handle.
          id = svc.value.resource_id;
        } else {
          miss_note = "lookup_service: service not ready (inactive/revoked)";
        }
      } else {
        auto ci = rt_.conclave_info(st->actor, st->conclave);
        if (!ci || ci.value.state != ConclaveState::Running)
          miss_note = "lookup_service: conclave not running (service not ready)";
      }
      if (!found || id == 0 || id >= kConclaveServiceMax) {
        TrapOutcome o = reject(kKernNotFound, miss_note);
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
      if (!mem.copy_in || !mem.copy_out)
        return reject(kKernInvalidArgument, "endpoint_call: no guest memory accessors");
      uint8_t buf[kL4IpcBufferSize];
      if (!mem.copy_in(mem.ctx, buf, a[3], sizeof buf))
        return reject(kKernInvalidArgument, "endpoint_call: buffer not readable");
      // Service resource id is resolved inside the attached conclave's service
      // table (dynamic handles and lookup references are not accepted here).
      auto svc = rt_.service_find_by_resource_id(st->actor, st->conclave, a[2]);
      if (!svc || !svc.value.active)
        return reject(kKernInvalidArgument, "endpoint_call: service id not in conclave service list");
      stats_.endpoint_calls++;
      // Software transport: run the service's registered handler (only static
      // services declared for a bound conclave can have one; production has no
      // declared entries, so production calls stop above).
      std::span<const uint8_t> request(buf, sizeof buf);
      auto reply = rt_.service_dispatch(st->actor, st->conclave, a[2], request);
      if (!reply) {
        const uint64_t kr = kernel_error_for(reply.error);
        if (reply.error == Error::Exited)
          return reject(kKernFailure, "endpoint_call: service revoked during call");
        if (reply.error == Error::Unsupported)
          return reject(kKernNotSupported, "endpoint_call: service handler NOT_SUPPORTED (protocol not implemented)");
        return reject(kr == kKernSuccess ? kKernFailure : kr, "endpoint_call: software transport failed");
      }
      if (reply.value.status != Error::Ok) {
        const uint64_t kr = kernel_error_for(reply.value.status);
        return reject(kr == kKernSuccess ? kKernFailure : kr, "endpoint_call: service handler error");
      }
      if (reply.value.payload.size() > sizeof buf)
        return reject(kKernInvalidArgument, "endpoint_call: reply exceeds L4 IPC buffer");
      uint8_t out[kL4IpcBufferSize] = {};
      if (!reply.value.payload.empty())
        std::memcpy(out, reply.value.payload.data(), reply.value.payload.size());
      if (!mem.copy_out(mem.ctx, a[3], out, sizeof out))
        return reject(kKernInvalidAddress, "endpoint_call: reply buffer not writable");
      stats_.endpoint_replies++;
      stats_.handled++;
      return TrapOutcome{kKernSuccess, "endpoint_call: software handler reply", {}};
    }
    default:
      // Native switch default: KERN_INVALID_ARGUMENT.
      return reject(kKernInvalidArgument, "unsupported operation");
  }
}

}  // namespace idroid::exclave_rt