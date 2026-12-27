// SPDX-License-Identifier: GPL-3.0-or-later
#include "trap88.h"

#include <cstring>
#include <string_view>

namespace idroid::exclave_rt {
namespace {
constexpr size_t kLookupStructSize = 0x98;
constexpr size_t kLookupNameMax = 0x80;
constexpr size_t kLookupOutOffset = 0x88;
constexpr size_t kNotifStructSize = 0x98;
constexpr size_t kNotifNameMax = 0x80;
constexpr size_t kNotifOutOffset = 0x90;

// Reads a NUL-terminated name from the first `max` bytes of buf. Returns false
// when no terminator is present or the name is empty.
bool read_name(const uint8_t* buf, size_t max, std::string_view* out) {
  const void* nul = std::memchr(buf, 0, max);
  if (!nul) return false;
  const size_t len = static_cast<size_t>(static_cast<const uint8_t*>(nul) - buf);
  if (len == 0) return false;
  *out = std::string_view(reinterpret_cast<const char*>(buf), len);
  return true;
}

void put_u32(uint8_t* p, uint32_t v) { std::memcpy(p, &v, sizeof v); }
void put_u64(uint8_t* p, uint64_t v) { std::memcpy(p, &v, sizeof v); }
}  // namespace

Trap88::Trap88(Runtime& runtime) : rt_(runtime) {}
Trap88::~Trap88() = default;

bool Trap88::ensure_locked(uint32_t pid, PidState*& out, const GuestMemory&, uint64_t* kr) {
  auto it = pids_.find(pid);
  if (it != pids_.end()) {
    out = &it->second;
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
  auto [ins, _] = pids_.emplace(pid, PidState{dom.value, task.value});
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

TrapStats Trap88::stats() const {
  std::lock_guard lock(mu_);
  return stats_;
}

void Trap88::pid_exit(uint32_t pid) {
  PidState st;
  {
    std::lock_guard lock(mu_);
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
  const uint64_t selector = a[1];
  auto reject = [&](uint64_t kr, const char* note) -> TrapOutcome {
    if (kr == kKernInvalidArgument) stats_.invalid++;
    else if (kr == kKernNotSupported) stats_.not_supported++;
    else stats_.failed++;
    return TrapOutcome{kr, note, {}};
  };

  switch (selector) {
    case kSelLaunchConclave: {
      // Trap tuple: (a0, S, 0, 0, 0, 0, 0, 0). The libsystem wrapper already
      // rejects non-zero a1/a2 locally; enforce it again here.
      if (a[2] != 0 || a[3] != 0 || a[4] != 0 || a[5] != 0 || a[6] != 0 || a[7] != 0)
        return reject(kKernInvalidArgument, "launch_conclave: unexpected non-zero argument");
      PidState* st = nullptr;
      uint64_t kr = kKernFailure;
      if (!ensure_locked(pid, st, mem, &kr)) return reject(kr, "launch_conclave: no isolation domain");
      auto conclave = rt_.conclave_create(st->actor);
      if (!conclave) return reject(kKernFailure, "launch_conclave: conclave_create failed");
      // No Conclave execution backend exists in this kernel: the runtime marks
      // the object Failed and refuses the transition. The failed object is
      // released immediately; the caller sees an honest kernel failure, never
      // a fake successful launch.
      const Error rc = rt_.conclave_start(st->actor, conclave.value);
      if (rc == Error::Ok) rt_.conclave_stop(st->actor, conclave.value);
      rt_.conclave_destroy(st->actor, conclave.value);
      stats_.conclave_launch_failed++;
      if (rc == Error::Ok) return reject(kKernFailure, "launch_conclave: backend returned without an execution context");
      return reject(kKernFailure, "launch_conclave: no conclave execution backend");
    }
    case kSelLookupService: {
      // Trap tuple: (a0, S, 0, struct*, 0x98, 0, 0, 0); name at +0 (0x80 max),
      // service id written back as u64 at +0x88.
      if (a[2] != 0 || a[5] != 0 || a[6] != 0 || a[7] != 0 || a[4] != kLookupStructSize)
        return reject(kKernInvalidArgument, "lookup_service: invalid arguments");
      if (!mem.copy_in || !mem.copy_out || a[3] == 0)
        return reject(kKernInvalidArgument, "lookup_service: no guest buffer");
      uint8_t buf[kLookupStructSize];
      if (!mem.copy_in(mem.ctx, buf, a[3], sizeof buf))
        return reject(kKernInvalidArgument, "lookup_service: buffer not readable");
      std::string_view name;
      if (!read_name(buf, kLookupNameMax, &name))
        return reject(kKernInvalidArgument, "lookup_service: name is not terminated or empty");
      PidState* st = nullptr;
      uint64_t kr = kKernFailure;
      if (!ensure_locked(pid, st, mem, &kr)) return reject(kr, "lookup_service: no isolation domain");
      auto ref = rt_.service_lookup(st->actor, name, rights::kSend);
      if (!ref) {
        TrapOutcome o = reject(kKernFailure, ref.error == Error::NotFound ? "lookup_service: no such service"
                                                                          : "lookup_service: lookup rejected");
        o.detail.assign(name.data(), name.size());
        return o;
      }
      put_u64(buf + kLookupOutOffset, ref.value.id);
      if (!mem.copy_out(mem.ctx, a[3], buf, sizeof buf)) {
        rt_.service_release(st->actor, ref.value);
        return reject(kKernInvalidArgument, "lookup_service: buffer not writable");
      }
      stats_.looked_up_found++;
      stats_.handled++;
      return TrapOutcome{kKernSuccess, "lookup_service: found", std::string(name)};
    }
    case kSelNotificationCreate: {
      // Trap tuple: (a0, S, 0, struct*, 0x98, 0, 0, 0); the wrapper copied the
      // name to +0 (0x80 max); the object id is written as u32 at +0x90.
      if (a[2] != 0 || a[5] != 0 || a[6] != 0 || a[7] != 0 || a[4] != kNotifStructSize)
        return reject(kKernInvalidArgument, "notification_create: invalid arguments");
      if (!mem.copy_in || !mem.copy_out || a[3] == 0)
        return reject(kKernInvalidArgument, "notification_create: no guest buffer");
      uint8_t buf[kNotifStructSize];
      if (!mem.copy_in(mem.ctx, buf, a[3], sizeof buf))
        return reject(kKernInvalidArgument, "notification_create: buffer not readable");
      std::string_view name;
      if (!read_name(buf, kNotifNameMax, &name))
        return reject(kKernInvalidArgument, "notification_create: name is not terminated or empty");
      PidState* st = nullptr;
      uint64_t kr = kKernFailure;
      if (!ensure_locked(pid, st, mem, &kr)) return reject(kr, "notification_create: no isolation domain");
      auto note = rt_.notification_create(st->actor, name);
      if (!note) return reject(kKernFailure, "notification_create: object creation failed");
      put_u32(buf + kNotifOutOffset, static_cast<uint32_t>(note.value.id));
      if (!mem.copy_out(mem.ctx, a[3], buf, sizeof buf)) {
        rt_.notification_destroy(st->actor, note.value);
        return reject(kKernInvalidArgument, "notification_create: buffer not writable");
      }
      stats_.notifications_created++;
      stats_.handled++;
      return TrapOutcome{kKernSuccess, "notification_create: created", std::string(name)};
    }
    case kSelEndpointCall: {
      // Trap tuple: (a0, S, a1, a2, 0x200, 0, 0, 0). The message transport
      // itself (Tightbeam wire format) is not implemented, so the call is
      // reported as not supported instead of being acknowledged.
      if (a[4] != 0x200) return reject(kKernInvalidArgument, "endpoint_call: invalid buffer length");
      return reject(kKernNotSupported, "endpoint_call: transport not implemented");
    }
    case kSelBoot: {
      // Boot semantics are not part of the verified selector contract; a
      // software runtime cannot honestly report an Exclave boot.
      return reject(kKernNotSupported, "boot: not supported");
    }
    default:
      return reject(kKernNotSupported, "unsupported selector");
  }
}

}  // namespace idroid::exclave_rt
