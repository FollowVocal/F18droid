// SPDX-License-Identifier: GPL-3.0-or-later
#include "kernel_glue.h"

#include "log.h"
#include "trap.h"
#include "trap88.h"

#include <cstring>
#include <ctime>
#include <cstdio>

namespace {
using namespace idroid::exclave_rt;

// Intentionally leaked: the runtime lives for the whole kernel process and
// must not be destroyed by static destructors while guest threads still run.
Runtime& runtime() {
  static Runtime* rt = new Runtime();
  return *rt;
}
Trap88& dispatcher() {
  static Trap88* t = new Trap88(runtime());
  return *t;
}
bool guest_copy_in(void*, void* dst, uint64_t src, size_t n) {
  return idroid::trap::copy_in(dst, src, n);
}
bool guest_copy_out(void*, uint64_t dst, const void* src, size_t n) {
  return idroid::trap::copy_out(dst, src, n);
}
}  // namespace

namespace idroid {

uint64_t exclave_ctl_trap(const uint64_t* a, int32_t pid) {
  GuestMemory mem{nullptr, guest_copy_in, guest_copy_out};
  const TrapOutcome out = dispatcher().ctl(static_cast<uint32_t>(pid), a, mem);
  // Always logged (one line per guest call): trap 88 traffic is rare (one
  // launch attempt per backboardd generation) and is the primary evidence
  // that the dispatcher, not the default KERN_NOT_SUPPORTED path, answered.
  // t= is this kernel process's CLOCK_MONOTONIC, the same clock the guest
  // stdio lines print as t=..., so trap 88 calls and guest messages can be put
  // on one timeline (FIX-08.18 P1-B). detail is the guest's own lookup name.
  struct timespec ts {};
  clock_gettime(CLOCK_MONOTONIC, &ts);
  char name[104];
  size_t n = out.detail.size() < 96 ? out.detail.size() : 96;
  size_t j = 0;
  for (size_t i = 0; i < n; i++) {
    const unsigned char c = static_cast<unsigned char>(out.detail[i]);
    name[j++] = (c >= 0x20 && c < 0x7f) ? static_cast<char>(c) : '?';
  }
  name[j] = 0;
  logf("exclave: trap88 t=%lld.%03lld pid=%d selector=%#llx kr=%llu (%s)%s%s%s", static_cast<long long>(ts.tv_sec),
       static_cast<long long>(ts.tv_nsec / 1000000), pid, static_cast<unsigned long long>(a[1]),
       static_cast<unsigned long long>(out.kr), out.note, j ? " name=\"" : "", j ? name : "", j ? "\"" : "");
  return out.kr;
}

void exclave_pid_exit(int32_t pid) {
  dispatcher().pid_exit(static_cast<uint32_t>(pid));
}

const char* exclave_spawn_diag_name(int state) {
  switch (state) {
    case kSpawnDiagNoAdesc: return "no_adesc";
    case kSpawnDiagNoRequest: return "no_request";
    case kSpawnDiagRequest: return "request";
    case kSpawnDiagInvalidSize: return "invalid_size";
    case kSpawnDiagNullPtr: return "null_ptr";
    case kSpawnDiagUnreadable: return "unreadable";
    case kSpawnDiagSetexec: return "setexec";
  }
  return "unknown";
}

namespace {
struct SpawnCounters {
  uint64_t spawns{};
  uint64_t with_adesc{};
  uint64_t no_request{};
  uint64_t requests{};
  uint64_t invalid{};
  uint64_t unreadable{};
  uint64_t setexec{};
};
SpawnCounters& spawn_counters() {
  static SpawnCounters* c = new SpawnCounters();
  return *c;
}
bool interesting_spawn_path(const char* p) {
  if (!p) return false;
  return std::strstr(p, "backboardd") || std::strstr(p, "SpringBoard") || std::strstr(p, "launchd") ||
         std::strstr(p, "runningboardd") || std::strstr(p, "BoardServices");
}
}  // namespace

void exclave_note_spawn(const char* path, int32_t pid, int state, uint64_t id_size, const char* conclave_id) {
  const char* id = conclave_id ? conclave_id : "";
  auto& c = spawn_counters();
  c.spawns++;
  if (state != kSpawnDiagNoAdesc) c.with_adesc++;
  switch (state) {
    case kSpawnDiagNoRequest: c.no_request++; break;
    case kSpawnDiagRequest:
      c.requests++;
      dispatcher().note_spawn_conclave(static_cast<uint32_t>(pid), id);
      break;
    case kSpawnDiagInvalidSize:
    case kSpawnDiagNullPtr:
      c.invalid++;
      dispatcher().note_spawn_invalid(static_cast<uint32_t>(pid), "");
      break;
    case kSpawnDiagUnreadable:
      c.unreadable++;
      dispatcher().note_spawn_invalid(static_cast<uint32_t>(pid), "");
      break;
    case kSpawnDiagSetexec:
      c.setexec++;
      dispatcher().note_spawn_invalid(static_cast<uint32_t>(pid), id);
      break;
    default: break;
  }
  const bool nonempty = state != kSpawnDiagNoAdesc && state != kSpawnDiagNoRequest;
  if (nonempty || interesting_spawn_path(path)) {
    logf("exclave: spawn diag pid=%d state=%s size=%llu id=\"%s\" path=%s (recorded only; not a bind)",
         pid, exclave_spawn_diag_name(state), static_cast<unsigned long long>(id_size), id,
         path ? path : "?");
  }
  if ((c.spawns % 64) == 0) {
    logf("exclave: spawn summary spawns=%llu with_adesc=%llu no_request=%llu requests=%llu invalid=%llu "
         "unreadable=%llu setexec=%llu (xnuproxy static table: empty -> no binds)",
         static_cast<unsigned long long>(c.spawns), static_cast<unsigned long long>(c.with_adesc),
         static_cast<unsigned long long>(c.no_request), static_cast<unsigned long long>(c.requests),
         static_cast<unsigned long long>(c.invalid), static_cast<unsigned long long>(c.unreadable),
         static_cast<unsigned long long>(c.setexec));
  }
}

}  // namespace idroid
