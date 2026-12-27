// SPDX-License-Identifier: GPL-3.0-or-later
#include "kernel_glue.h"

#include "log.h"
#include "trap.h"
#include "trap88.h"

#include <cstring>
#include <ctime>
#include <cstdio>
#include <span>

namespace {
using namespace idroid::exclave_rt;

// Software-only conclave execution backend. This platform has no ExclaveCore /
// ExclaveKit / SPTM; a launched conclave is a software object whose declared
// static services become active. It grants no hardware isolation or secure
// indicator guarantees and is labelled as software compatibility everywhere.
Error software_conclave_backend(void*, Handle, bool) { return Error::Ok; }

// Software handler for the statically declared com.apple.backboardd.SILManager
// service. The service is genuinely reachable (lookup + endpoint_call route
// here); its Tightbeam / SILServer wire protocol is NOT implemented yet, so the
// handler records the request bytes as evidence (1268's experiment question) and
// answers NOT_SUPPORTED instead of faking a reply.
Error silmanager_diag_handler(void*, std::span<const uint8_t> req, Bytes&) {
  static uint64_t calls = 0;
  const uint64_t call = ++calls;
  idroid::logf("exclave: silmgr request #%llu size=%zu (protocol not implemented; recorded only)",
       static_cast<unsigned long long>(call), req.size());
  char line[160];
  for (size_t off = 0; off < req.size(); off += 32) {
    size_t j = 0;
    for (size_t i = off; i < off + 32 && i < req.size(); i++)
      j += static_cast<size_t>(std::snprintf(line + j, sizeof line - j, "%02x", req[i]));
    idroid::logf("exclave: silmgr req #%llu +%03zu %s", static_cast<unsigned long long>(call), off, line);
  }
  return Error::Unsupported;
}

// Static resource declarations (xnuproxy CONCLAVEMANAGER / SERVICE analogue).
// Names are NOT invented: the conclave name is the DEVICE OBSERVED posix_spawn
// conclave_id from the 1267 run, the service name is the FIX-08.19
// BINARY VERIFIED resource name. Only what has evidence is declared.
void register_static_resources(Runtime& rt) {
  auto c = rt.declare_static_conclave("com.apple.backboardd.conclave");
  if (c) {
    rt.declare_static_service("com.apple.backboardd.conclave", "com.apple.backboardd.SILManager",
                              silmanager_diag_handler, nullptr);
  }
  rt.set_conclave_backend(software_conclave_backend, nullptr);
}

// Intentionally leaked: the runtime lives for the whole kernel process and
// must not be destroyed by static destructors while guest threads still run.
Runtime& runtime() {
  static Runtime* rt = [] {
    Runtime* r = new Runtime();
    register_static_resources(*r);
    return r;
  }();
  return *rt;
}
Trap88& dispatcher() {
  static Trap88* t = [] {
    Trap88* d = new Trap88(runtime());
    // Software-only conclave compatibility (no ExclaveCore / ExclaveKit / SPTM
    // on this host): under a software backend the ExclaveCore/ExclaveKit boot
    // waits are modelled as satisfied by the software backend itself. Without
    // a backend the state stays false and bound tasks keep failing honestly.
    if (runtime().has_conclave_backend()) d->set_exclave_boot_state(true, true);
    return d;
  }();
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
  if (out.kr == kKernDenied) {
    // 1269 diagnostic: which state did the dispatcher of THIS guest process
    // see? (Each guest process is a host fork() with its own copy of the
    // dispatcher; a binding made in another process is not visible here.)
    const auto bi = dispatcher().binding_info(static_cast<uint32_t>(pid));
    logf("exclave: deny53 pid=%d state=%s conclave=%d requested=\"%s\"", pid, binding_state_name(bi.binding),
         bi.has_conclave ? 1 : 0, bi.requested_id.c_str());
  }
  return out.kr;
}

void exclave_pid_exit(int32_t pid) {
  const auto bi = dispatcher().binding_info(static_cast<uint32_t>(pid));
  if (bi.binding != BindingState::None || bi.has_conclave)
    logf("exclave: pid_exit pid=%d state=%s conclave=%d", pid, binding_state_name(bi.binding),
         bi.has_conclave ? 1 : 0);
  dispatcher().pid_exit(static_cast<uint32_t>(pid));
}

void exclave_resolve_spawn_binding(int32_t pid) {
  if (pid <= 0) return;
  const auto before = dispatcher().binding_info(static_cast<uint32_t>(pid));
  if (before.binding == BindingState::None) return;
  const uint64_t kr = dispatcher().resolve_spawn_binding(static_cast<uint32_t>(pid));
  const auto bi = dispatcher().binding_info(static_cast<uint32_t>(pid));
  logf("exclave: spawn binding pid=%d id=\"%s\" state=%s kr=%llu conclave=%d", pid,
       bi.requested_id.c_str(), binding_state_name(bi.binding), static_cast<unsigned long long>(kr),
       bi.has_conclave ? 1 : 0);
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
