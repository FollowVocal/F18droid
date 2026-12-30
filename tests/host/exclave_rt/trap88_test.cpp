// SPDX-License-Identifier: GPL-3.0-or-later
// Host integration tests for the trap 88 dispatcher (production source) with a
// fake guest address space standing in for the kernel's copyin/copyout.
//
// FIX-08.19 aligned the expectations with XNU xnu-11417.140.69
// _exclaves_ctl_trap: flags != 0 -> 4; BOOT first; unbound task -> 53;
// EXCLAVECORE / EXCLAVEKIT boot wait -> 46; then per-op switch.
//
// FIX-08.20 adds the reviewed fixes:
//   * SERVICE resource ids (trap 88 r_id / endpoint_call identifier, 0..191)
//     are a separate namespace from dynamic object handles; 191 valid,
//     192/193 rejected; ids stable across lookups; no reuse after revoke;
//     cross-domain and cross-conclave isolation.
//   * BindingState: None / Requested / Invalid / Unresolved / Bound. A
//     recorded posix_spawn conclave_id is never treated as a bind; production
//     has an EMPTY static resource table (nothing invented), so requests end
//     Unresolved and trap 88 gives 53.
//   * Full software-only path with non-production test resources
//     ("test.*"): static declaration -> task binding -> launch (software
//     backend) -> service ready -> lookup -> endpoint call -> revoke/stop ->
//     restart -> destroy.
//   * Portable integer literals (no mixed uint64_t / unsigned long long
//     initializer lists; builds with GCC as well as Clang).
#include "trap88.h"

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <vector>

using namespace idroid::exclave_rt;

static int g_failed = 0;
static int g_checks = 0;
#define CHECK(cond)                                                   \
  do {                                                                \
    g_checks++;                                                       \
    if (!(cond)) {                                                    \
      std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);     \
      g_failed++;                                                     \
    }                                                                 \
  } while (0)

namespace {
constexpr uint64_t kBase = 0x100000;
constexpr size_t kRegion = 0x4000;

constexpr uint64_t kSelNamedBufferCreate = 0x02000000;
constexpr uint64_t kSelUnknown3 = 0x03000000;
constexpr uint64_t kSelUnknown8 = 0x08000000;
constexpr uint64_t kSelUnknownA = 0x0a000000;
constexpr uint64_t kSelUnknownF = 0x0f000000;
constexpr uint64_t kSelNone = 0x00000000;

struct FakeGuest {
  std::vector<uint8_t> mem = std::vector<uint8_t>(kRegion, 0);
  bool writable{true};
};

bool fake_copy_in(void* ctx, void* dst, uint64_t src, size_t n) {
  auto* g = static_cast<FakeGuest*>(ctx);
  if (src < kBase || n > kRegion || src - kBase > kRegion - n) return false;
  std::memcpy(dst, g->mem.data() + (src - kBase), n);
  return true;
}
bool fake_copy_out(void* ctx, uint64_t dst, const void* src, size_t n) {
  auto* g = static_cast<FakeGuest*>(ctx);
  if (!g->writable) return false;
  if (dst < kBase || n > kRegion || dst - kBase > kRegion - n) return false;
  std::memcpy(g->mem.data() + (dst - kBase), src, n);
  return true;
}
GuestMemory memory_for(FakeGuest& g) { return GuestMemory{&g, fake_copy_in, fake_copy_out}; }

void put_name(FakeGuest& g, uint64_t addr, const std::string& name) {
  const size_t off = static_cast<size_t>(addr - kBase);
  std::memset(g.mem.data() + off, 0, 0x98);
  std::memcpy(g.mem.data() + off, name.c_str(), name.size() + 1);
}
uint64_t get_u64(const FakeGuest& g, uint64_t addr) {
  uint64_t v = 0;
  std::memcpy(&v, g.mem.data() + (addr - kBase), sizeof v);
  return v;
}
uint32_t get_u32(const FakeGuest& g, uint64_t addr) {
  uint32_t v = 0;
  std::memcpy(&v, g.mem.data() + (addr - kBase), sizeof v);
  return v;
}

// Software-only conclave execution backend used by the tests.
Error ok_backend(void*, Handle, bool) { return Error::Ok; }
Error echo_handler(void*, std::span<const uint8_t> req, Bytes& reply) {
  reply.assign(req.begin(), req.end());
  return Error::Ok;
}
Error xor_handler(void*, std::span<const uint8_t> req, Bytes& reply) {
  reply.assign(req.begin(), req.end());
  for (auto& b : reply) b = static_cast<uint8_t>(b ^ 0x5a);
  return Error::Ok;
}
Error fail_handler(void*, std::span<const uint8_t>, Bytes&) { return Error::PermissionDenied; }

uint64_t g_record_calls = 0;
size_t g_record_size = 0;
Bytes g_record_req;
Error record_unsupported_handler(void*, std::span<const uint8_t> req, Bytes&) {
  g_record_calls++;
  g_record_size = req.size();
  g_record_req.assign(req.begin(), req.end());
  return Error::Unsupported;
}

struct Call {
  uint64_t a[8]{};
  TrapOutcome run(Trap88& t, uint32_t pid, FakeGuest& g) { return t.ctl(pid, a, memory_for(g)); }
  Call with(uint64_t sel) const {
    Call c = *this;
    c.a[1] = sel;
    return c;
  }
};

struct LookupResult {
  TrapOutcome out;
  uint64_t id{};
  uint32_t port{};
  bool ok() const { return out.kr == kKernSuccess; }
};

LookupResult lookup(Trap88& t, uint32_t pid, FakeGuest& g, uint64_t buf, const std::string& name,
                    uint64_t a0 = 0, uint64_t a2 = 0, uint64_t size = kResourceUserSize) {
  put_name(g, buf, name);
  Call c;
  c.a[1] = kSelLookupService;
  c.a[0] = a0;
  c.a[2] = a2;
  c.a[3] = buf;
  c.a[4] = size;
  LookupResult r;
  r.out = c.run(t, pid, g);
  r.id = get_u64(g, buf + kResourceIdOffset);
  r.port = get_u32(g, buf + kResourcePortOffset);
  return r;
}

TrapOutcome endpoint_call(Trap88& t, uint32_t pid, FakeGuest& g, uint64_t buf, uint64_t id,
                          uint64_t size = kL4IpcBufferSize, uint64_t a0 = 0) {
  Call c;
  c.a[1] = kSelEndpointCall;
  c.a[0] = a0;
  c.a[2] = id;
  c.a[3] = buf;
  c.a[4] = size;
  return c.run(t, pid, g);
}
}  // namespace

int main() {
  // --- A. production shape: no attached conclave, no boot -------------------
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    const uint64_t buf = kBase + 0x100;
    // Empty static table is the production shape: nothing may resolve.
    CHECK(!rt.has_static_conclave("com.apple.backboardd"));
    for (uint64_t sel : {kSelLaunchConclave, kSelLookupService, kSelEndpointCall}) {
      Call c;
      c.a[1] = sel | 1;
      CHECK(c.run(t, 50, g).kr == kKernInvalidArgument);
    }
    // Unbound task: every non-BOOT op is KERN_DENIED before the op switch,
    // and nothing is created in the runtime (no lazy per-PID domain).
    const uint64_t unbound_sels[] = {kSelLaunchConclave, kSelLookupService, kSelEndpointCall,
                                     kSelNamedBufferCreate, kSelUnknown3, kSelUnknown8,
                                     kSelUnknownA, kSelUnknownF, kSelNone};
    for (uint64_t sel : unbound_sels) {
      Call c;
      c.a[1] = sel;
      c.a[3] = buf;
      c.a[4] = 0x98;
      put_name(g, buf, "com.apple.backboardd.SILManager");
      auto out = c.run(t, 50, g);
      CHECK(out.kr == kKernDenied);
      CHECK(std::strstr(out.note, "no attached conclave") != nullptr);
    }
    // BOOT is handled before the gate: name must be MACH_PORT_NULL (20), then
    // an honest NOT_SUPPORTED because there is no ExclaveCore/SPTM boot path.
    {
      Call c = Call{}.with(kSelBoot);
      CHECK(c.run(t, 1, g).kr == kKernNotSupported);
      c.a[0] = 1;
      CHECK(c.run(t, 1, g).kr == kKernInvalidCapability);
    }
    auto s = t.stats();
    CHECK(s.denied == 9);
    CHECK(s.invalid == 4);  // 3 flag rejections + non-null boot name
    CHECK(s.not_supported == 1);
    CHECK(s.domains_created == 0);
    CHECK(t.domain_for(50).id == 0 && t.actor_for(50).task.id == 0);
    auto st = rt.stats();
    CHECK(st.domains == 0 && st.tasks == 0 && st.conclaves == 0);
  }

  // --- B. direct attach model: bind rules, boot gates, non-destructive launch
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    const uint32_t pid = 60;
    Actor actor = t.ensure_actor(pid);
    CHECK(actor.domain.id != 0 && actor.task.id != 0);
    auto conc = rt.conclave_create(actor);
    CHECK(conc);
    // Other pid cannot bind a conclave it does not own.
    CHECK(t.attach_conclave(61, conc.value) == kKernInvalidArgument);
    CHECK(t.attach_conclave(pid, conc.value) == kKernSuccess);
    CHECK(t.conclave_for(pid) == conc.value);
    CHECK(t.stats().conclaves_attached == 1);
    // Binding a second conclave to an already bound pid is rejected.
    auto conc_extra = rt.conclave_create(actor);
    CHECK(conc_extra);
    CHECK(t.attach_conclave(pid, conc_extra.value) == kKernInvalidArgument);
    // Attach requires Created state: a Failed (unbacked start) conclave is rejected.
    CHECK(rt.conclave_start(actor, conc_extra.value) == Error::Unsupported);
    CHECK(rt.conclave_info(actor, conc_extra.value).value.state == ConclaveState::Failed);
    CHECK(t.attach_conclave(62, conc_extra.value) == kKernInvalidArgument);

    // Bound but not booted: EXCLAVECORE gate -> 46 for launch and lookup.
    {
      Call c;
      c.a[1] = kSelLaunchConclave;
      auto out = c.run(t, pid, g);
      CHECK(out.kr == kKernNotSupported);
      CHECK(std::strstr(out.note, "EXCLAVECORE") != nullptr);
      c.a[1] = kSelLookupService;
      c.a[3] = kBase + 0x100;
      c.a[4] = 0x98;
      put_name(g, c.a[3], "com.apple.backboardd.SILManager");
      CHECK(c.run(t, pid, g).kr == kKernNotSupported);
    }
    // EXCLAVECORE booted but EXCLAVEKIT not: still 46, different note.
    t.set_exclave_boot_state(true, false);
    {
      Call c;
      c.a[1] = kSelLookupService;
      c.a[3] = kBase + 0x100;
      c.a[4] = 0x98;
      put_name(g, c.a[3], "com.apple.backboardd.SILManager");
      auto out = c.run(t, pid, g);
      CHECK(out.kr == kKernNotSupported);
      CHECK(std::strstr(out.note, "EXCLAVEKIT") != nullptr);
    }
    t.set_exclave_boot_state(true, true);
    auto s0 = t.stats();
    CHECK(s0.conclave_launch_failed == 0);  // the boot gate never touches the object
    CHECK(rt.conclave_info(actor, conc.value).value.state == ConclaveState::Created);
    // Launch without a backend: NOT_SUPPORTED, binding and Created state kept.
    {
      Call c = Call{}.with(kSelLaunchConclave);
      auto out = c.run(t, pid, g);
      CHECK(out.kr == kKernNotSupported);
      CHECK(std::strstr(out.note, "no conclave execution backend") != nullptr);
    }
    CHECK(rt.conclave_info(actor, conc.value).value.state == ConclaveState::Created);
    auto st = rt.stats();
    CHECK(st.conclaves == 2 && st.running_conclaves == 0);
    CHECK(t.stats().conclave_launch_failed == 1);
    // With a backend the same call starts the bound object (state Running).
    rt.set_conclave_backend(ok_backend, nullptr);
    {
      Call c = Call{}.with(kSelLaunchConclave);
      auto out = c.run(t, pid, g);
      CHECK(out.kr == kKernSuccess);
      CHECK(std::strstr(out.note, "conclave started") != nullptr);
    }
    CHECK(rt.conclave_info(actor, conc.value).value.state == ConclaveState::Running);
    CHECK(rt.stats().running_conclaves == 1 && t.stats().conclave_launched == 1);
    // A second launch of a Running conclave: the runtime state machine rejects it.
    {
      Call c = Call{}.with(kSelLaunchConclave);
      CHECK(c.run(t, pid, g).kr == kKernFailure);
    }
    // A stopped conclave can be launched again.
    CHECK(rt.conclave_stop(actor, conc.value) == Error::Ok);
    {
      Call c = Call{}.with(kSelLaunchConclave);
      CHECK(c.run(t, pid, g).kr == kKernSuccess);
    }
    CHECK(rt.stats().running_conclaves == 1);
    {
      Call c = Call{}.with(kSelLaunchConclave);
      c.a[0] = 0x103;  // name must be MACH_PORT_NULL
      CHECK(c.run(t, pid, g).kr == kKernInvalidCapability);
    }
    // Reserved launch arguments (identifier/buffer/size) are not inspected,
    // as in native task_launch_conclave(name).
    {
      Call c = Call{}.with(kSelLaunchConclave);
      c.a[2] = 0x1122334455667788ull;
      c.a[3] = 0xdead;
      c.a[4] = 0xbeef;
      CHECK(rt.conclave_stop(actor, conc.value) == Error::Ok);
      CHECK(c.run(t, pid, g).kr == kKernSuccess);
    }
    t.pid_exit(pid);
    t.pid_exit(61);  // state created by the rejected attach attempts
    t.pid_exit(62);
    CHECK(t.conclave_for(pid).id == 0);
    CHECK(rt.stats().domains == 0 && rt.stats().conclaves == 0);
  }

  // --- C. full software path with independent test resources ----------------
  // static declaration -> Task binding -> launch -> service ready -> lookup ->
  // endpoint call -> stop/revoke -> restart (stable id) -> destroy.
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    const uint32_t pid = 80;
    const uint64_t name_buf = kBase + 0x100;
    const uint64_t l4_buf = kBase + 0x400;

    // Static table: test-only names, never production service names.
    CHECK(rt.declare_static_conclave("").error == Error::InvalidArgument);
    CHECK(rt.declare_static_conclave("bad name with spaces").error == Error::InvalidArgument);
    auto sc = rt.declare_static_conclave("test.conclave.alpha");
    CHECK(sc && sc.value == 1);
    CHECK(rt.declare_static_conclave("test.conclave.alpha").error == Error::Conflict);
    CHECK(rt.declare_static_service("test.conclave.missing", "test.service.echo", xor_handler) ==
          Error::NotFound);
    CHECK(rt.declare_static_service("test.conclave.alpha", "test.service.echo", nullptr) ==
          Error::InvalidArgument);
    CHECK(rt.declare_static_service("test.conclave.alpha", "test.service.echo", xor_handler) == Error::Ok);
    CHECK(rt.declare_static_service("test.conclave.alpha", "test.service.echo", xor_handler) ==
          Error::Conflict);

    // 1. Spawn request recorded, NOT bound.
    t.note_spawn_conclave(pid, "test.conclave.alpha");
    {
      auto bi = t.binding_info(pid);
      CHECK(bi.binding == BindingState::Requested);
      CHECK(bi.requested_id == "test.conclave.alpha");
      CHECK(!bi.has_conclave && !bi.conclave_running && bi.active_services == 0);
      CHECK(!bi.backend_available);
      CHECK(!bi.exclavecore_booted && !bi.exclavekit_booted);
    }
    CHECK(t.conclave_for(pid).id == 0);
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pid, g).kr == kKernDenied);
    CHECK(lookup(t, pid, g, name_buf, "test.service.echo").out.kr == kKernDenied);

    // 2. Resolve against the static table: real bind (attach).
    CHECK(t.resolve_spawn_binding(pid) == kKernSuccess);
    CHECK(t.resolve_spawn_binding(pid) == kKernSuccess);  // idempotent
    CHECK(t.conclave_for(pid).id != 0);
    {
      auto bi = t.binding_info(pid);
      CHECK(bi.binding == BindingState::Bound);
      CHECK(bi.has_conclave);
      CHECK(bi.conclave_state == ConclaveState::Created);
      CHECK(!bi.conclave_running && bi.active_services == 0);
      CHECK(t.stats().bindings_resolved == 1);
    }
    t.set_exclave_boot_state(true, true);
    // Launch without backend: refused honestly, object stays Created.
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pid, g).kr == kKernNotSupported);
    {
      auto bi = t.binding_info(pid);
      CHECK(!bi.backend_available && !bi.conclave_running && bi.conclave_state == ConclaveState::Created);
    }
    // Bound + booted but not launched: service not ready -> 56 with that note.
    {
      auto l = lookup(t, pid, g, name_buf, "test.service.echo");
      CHECK(l.out.kr == kKernNotFound);
      CHECK(std::strstr(l.out.note, "conclave not running") != nullptr);
      CHECK(endpoint_call(t, pid, g, l4_buf, 1).kr == kKernInvalidArgument);
    }

    // 3. Software backend: launch -> Running -> declared service ready.
    rt.set_conclave_backend(ok_backend, nullptr);
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pid, g).kr == kKernSuccess);
    {
      auto bi = t.binding_info(pid);
      CHECK(bi.backend_available && bi.conclave_running);
      CHECK(bi.conclave_state == ConclaveState::Running);
      CHECK(bi.active_services == 1);
    }
    // 4. Lookup: returns the SERVICE resource id (1), stable, not a handle.
    auto l1 = lookup(t, pid, g, name_buf, "test.service.echo");
    CHECK(l1.ok());
    CHECK(l1.id == 1);
    CHECK(l1.id < kConclaveServiceMax);
    CHECK(l1.port == 0);
    CHECK(l1.out.detail == "test.service.echo");
    auto l2 = lookup(t, pid, g, name_buf, "test.service.echo");
    CHECK(l2.ok() && l2.id == l1.id);
    CHECK(rt.stats().service_refs == 0);  // lookup creates no reference handle
    // identifier / size2 are not inspected by native lookup_services.
    CHECK(lookup(t, pid, g, name_buf, "test.service.echo", 0, 7).ok());
    // Argument / buffer checks.
    CHECK(lookup(t, pid, g, name_buf, "test.service.echo", 1).out.kr == kKernInvalidCapability);
    CHECK(lookup(t, pid, g, name_buf, "test.service.echo", 0, 0, 0x90).out.kr == kKernInvalidArgument);
    {
      put_name(g, name_buf, "test.service.echo");
      Call c = Call{}.with(kSelLookupService);
      c.a[3] = kBase + kRegion - 8;
      c.a[4] = kResourceUserSize;
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      std::memset(g.mem.data() + 0x100, 'A', 0x98);
      c.a[3] = name_buf;
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);  // unterminated name
      put_name(g, name_buf, "test.service.echo");
      g.writable = false;
      CHECK(lookup(t, pid, g, name_buf, "test.service.echo").out.kr == kKernInvalidAddress);
      g.writable = true;
    }
    // Unknown service in a Running conclave: 56, distinct note.
    {
      auto miss = lookup(t, pid, g, name_buf, "test.service.missing");
      CHECK(miss.out.kr == kKernNotFound);
      CHECK(std::strstr(miss.out.note, "no such service in conclave service list") != nullptr);
    }
    // r_type at +0x80 is left untouched by lookup.
    {
      std::memset(g.mem.data() + 0x100, 0, 0x98);
      std::memcpy(g.mem.data() + 0x100, "test.service.echo", 18);
      for (int i = 0x80; i < 0x88; i++) g.mem[0x100 + i] = static_cast<uint8_t>(0xa5);
      Call lc = Call{}.with(kSelLookupService);
      lc.a[3] = name_buf;
      lc.a[4] = kResourceUserSize;
      CHECK(lc.run(t, pid, g).kr == kKernSuccess);
      CHECK(get_u64(g, name_buf + kResourceIdOffset) == 1);
      bool preserved = true;
      for (int i = 0x80; i < 0x88; i++)
        if (g.mem[0x100 + i] != 0xa5) preserved = false;
      CHECK(preserved);
    }

    // 5. endpoint_call: real software request/response through the handler.
    {
      const size_t off = static_cast<size_t>(l4_buf - kBase);
      for (size_t i = 0; i < kL4IpcBufferSize; i++) g.mem[off + i] = static_cast<uint8_t>(i * 7 + 3);
      auto out = endpoint_call(t, pid, g, l4_buf, 1);
      CHECK(out.kr == kKernSuccess);
      CHECK(std::strstr(out.note, "software handler reply") != nullptr);
      bool echoed = true;
      for (size_t i = 0; i < kL4IpcBufferSize; i++) {
        const uint8_t want = static_cast<uint8_t>((i * 7 + 3) ^ 0x5a);
        if (g.mem[off + i] != want) echoed = false;
      }
      CHECK(echoed);
      CHECK(t.stats().endpoint_replies == 1);
      // Boundary ids: 0, 192, 193 rejected with 4; no service was called.
      const uint64_t before = t.stats().endpoint_calls;
      CHECK(endpoint_call(t, pid, g, l4_buf, 0).kr == kKernInvalidArgument);
      CHECK(endpoint_call(t, pid, g, l4_buf, 192).kr == kKernInvalidArgument);
      CHECK(endpoint_call(t, pid, g, l4_buf, 193).kr == kKernInvalidArgument);
      CHECK(endpoint_call(t, pid, g, l4_buf, 1, 0x100).kr == kKernInvalidArgument);
      CHECK(endpoint_call(t, pid, g, l4_buf, 1, kL4IpcBufferSize, 0x1).kr == kKernInvalidCapability);
      CHECK(endpoint_call(t, pid, g, kBase + kRegion - 16, 1).kr == kKernInvalidArgument);
      CHECK(t.stats().endpoint_calls == before);  // only the valid call reached dispatch
      g.writable = false;
      CHECK(endpoint_call(t, pid, g, l4_buf, 1).kr == kKernInvalidAddress);
      g.writable = true;
      CHECK(t.stats().endpoint_calls == before + 1);  // reached dispatch, reply copyout failed
    }

    // 6. Stop: static service removed, lookup says not ready, endpoint 4.
    Actor actor = t.actor_for(pid);
    Handle conc = t.conclave_for(pid);
    CHECK(rt.conclave_stop(actor, conc) == Error::Ok);
    {
      auto bi = t.binding_info(pid);
      CHECK(!bi.conclave_running && bi.active_services == 0);
      CHECK(bi.conclave_state == ConclaveState::Stopped);
      CHECK(bi.binding == BindingState::Bound);
    }
    {
      auto l = lookup(t, pid, g, name_buf, "test.service.echo");
      CHECK(l.out.kr == kKernNotFound);
      CHECK(std::strstr(l.out.note, "conclave not running") != nullptr);
      CHECK(endpoint_call(t, pid, g, l4_buf, 1).kr == kKernInvalidArgument);
    }
    // 7. Restart: service comes back with the SAME resource id (stable).
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pid, g).kr == kKernSuccess);
    {
      auto l = lookup(t, pid, g, name_buf, "test.service.echo");
      CHECK(l.ok() && l.id == 1);
      CHECK(endpoint_call(t, pid, g, l4_buf, 1).kr == kKernSuccess);
      CHECK(t.stats().endpoint_replies == 2);
    }

    // 8. Same-name dynamic re-registration gets a NEW resource id; the old id
    //    no longer resolves (never reused within a domain generation).
    {
      auto reg = rt.service_register(actor, conc, "test.service.dyn", xor_handler);
      CHECK(reg);
      auto si = rt.service_info(actor, reg.value);
      CHECK(si && si.value.resource_id == 2);
      auto l = lookup(t, pid, g, name_buf, "test.service.dyn");
      CHECK(l.ok() && l.id == 2);
      CHECK(endpoint_call(t, pid, g, l4_buf, 2).kr == kKernSuccess);
      CHECK(rt.service_unregister(actor, reg.value) == Error::Ok);
      CHECK(lookup(t, pid, g, name_buf, "test.service.dyn").out.kr == kKernNotFound);
      CHECK(endpoint_call(t, pid, g, l4_buf, 2).kr == kKernInvalidArgument);
      auto reg2 = rt.service_register(actor, conc, "test.service.dyn", echo_handler);
      CHECK(reg2);
      auto si2 = rt.service_info(actor, reg2.value);
      CHECK(si2 && si2.value.resource_id == 3);
      auto l2d = lookup(t, pid, g, name_buf, "test.service.dyn");
      CHECK(l2d.ok() && l2d.id == 3 && l2d.id != 2);
      CHECK(endpoint_call(t, pid, g, l4_buf, 2).kr == kKernInvalidArgument);  // stale id
      CHECK(endpoint_call(t, pid, g, l4_buf, 3).kr == kKernSuccess);
      CHECK(rt.service_unregister(actor, reg2.value) == Error::Ok);
      CHECK(lookup(t, pid, g, name_buf, "test.service.echo").ok());
    }

    // 9. Destroy on pid exit.
    t.pid_exit(pid);
    CHECK(t.conclave_for(pid).id == 0);
    CHECK(t.binding_info(pid).binding == BindingState::None);
    auto st = rt.stats();
    CHECK(st.domains == 0 && st.conclaves == 0 && st.services == 0 && st.active_services == 0);
  }

  // --- D. binding states: None / Invalid / Unresolved / late declaration ---
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    const uint64_t buf = kBase + 0x100;
    // None
    {
      auto bi = t.binding_info(85);
      CHECK(bi.binding == BindingState::None && bi.requested_id.empty() && !bi.has_conclave);
      CHECK(t.resolve_spawn_binding(85) == kKernInvalidArgument);
      CHECK(t.binding_info(85).binding == BindingState::None);
    }
    // Invalid: explicit invalid note
    t.note_spawn_invalid(83, "bad");
    CHECK(t.binding_info(83).binding == BindingState::Invalid);
    CHECK(t.resolve_spawn_binding(83) == kKernInvalidArgument);
    // Invalid: empty and over-long ids (native: 0 < size <= 128)
    t.note_spawn_conclave(84, "");
    CHECK(t.binding_info(84).binding == BindingState::Invalid);
    std::string long_id(200, 'x');
    t.note_spawn_conclave(86, long_id);
    CHECK(t.binding_info(86).binding == BindingState::Invalid);
    CHECK(t.requested_conclave_id(86).size() == kMaxConclaveName - 1);
    CHECK(t.resolve_spawn_binding(86) == kKernInvalidArgument);
    CHECK(t.stats().spawn_conclave_invalid >= 3);
    // Unresolved: request recorded, resource not in the (empty) table.
    t.note_spawn_conclave(81, "test.unknown.conclave");
    CHECK(t.binding_info(81).binding == BindingState::Requested);
    CHECK(t.resolve_spawn_binding(81) == kKernNotFound);
    CHECK(t.binding_info(81).binding == BindingState::Unresolved);
    CHECK(t.conclave_for(81).id == 0);
    CHECK(t.domain_for(81).id == 0);  // unresolved request creates no task/domain
    CHECK(Call{}.with(kSelLaunchConclave).run(t, 81, g).kr == kKernDenied);
    CHECK(t.stats().spawn_conclave_unresolved == 1);
    // Late declaration: the SAME pending request now resolves and binds.
    auto decl = rt.declare_static_conclave("test.unknown.conclave");
    CHECK(decl);
    CHECK(t.resolve_spawn_binding(81) == kKernSuccess);
    CHECK(t.binding_info(81).binding == BindingState::Bound);
    CHECK(t.conclave_for(81).id != 0);
    CHECK(t.stats().bindings_resolved == 1);
    t.pid_exit(81);
    // Production-shaped request for the real SILManager name: recorded only,
    // never bound (no table entry is invented).
    t.note_spawn_conclave(90, "com.apple.backboardd");
    CHECK(t.binding_info(90).binding == BindingState::Requested);
    CHECK(t.resolve_spawn_binding(90) == kKernNotFound);
    {
      auto bi = t.binding_info(90);
      CHECK(bi.binding == BindingState::Unresolved && !bi.has_conclave);
      CHECK(bi.requested_id == "com.apple.backboardd");
      CHECK(!bi.backend_available);
    }
    CHECK(Call{}.with(kSelLaunchConclave).run(t, 90, g).kr == kKernDenied);
    CHECK(lookup(t, 90, g, buf, "com.apple.backboardd.SILManager").out.kr == kKernDenied);
    CHECK(t.stats().bindings_resolved == 1);
    t.pid_exit(90);
    CHECK(t.binding_info(90).binding == BindingState::None);
    CHECK(t.requested_conclave_id(90).empty());
  }

  // --- E. resource id namespace: boundaries 191/192/193, order independence -
  {
    Runtime rt;
    rt.set_conclave_backend(ok_backend, nullptr);
    Trap88 t(rt);
    t.set_exclave_boot_state(true, true);
    FakeGuest g;
    const uint32_t pid = 100;
    const uint64_t name_buf = kBase + 0x100;
    const uint64_t l4_buf = kBase + 0x400;
    Actor actor = t.ensure_actor(pid);
    // Allocate a lot of OTHER objects first: service resource ids must not
    // depend on the dynamic object allocation order.
    for (int i = 0; i < 300; i++) {
      auto b = rt.buffer_create(actor, 8);
      CHECK(b);
    }
    for (int i = 0; i < 300; i++) {
      auto n = rt.notification_create(actor, "test.note");
      CHECK(n);
    }
    auto conc = rt.conclave_create(actor);
    CHECK(conc);
    CHECK(t.attach_conclave(pid, conc.value) == kKernSuccess);
    CHECK(rt.conclave_start(actor, conc.value) == Error::Ok);
    // 191 services: resource ids 1..191 (191 is valid; < 192).
    uint64_t id_first = 0, id_last = 0;
    for (int i = 0; i < 191; i++) {
      char nm[32];
      std::snprintf(nm, sizeof nm, "test.svc.%03d", i);
      auto reg = rt.service_register(actor, conc.value, nm, echo_handler);
      CHECK(reg);
      if (!reg) break;
      auto si = rt.service_info(actor, reg.value);
      CHECK(si && si.value.resource_id == static_cast<uint64_t>(i + 1));
      if (i == 0) id_first = si.value.resource_id;
      if (i == 190) id_last = si.value.resource_id;
    }
    CHECK(id_first == 1 && id_last == 191);
    // 192nd service: resource id space exhausted (honest failure, no wrap).
    CHECK(rt.service_register(actor, conc.value, "test.svc.overflow", echo_handler).error ==
          Error::Exhausted);
    {
      auto l = lookup(t, pid, g, name_buf, "test.svc.190");
      CHECK(l.ok() && l.id == 191);
      CHECK(lookup(t, pid, g, name_buf, "test.svc.000").id == 1);
    }
    CHECK(endpoint_call(t, pid, g, l4_buf, 191).kr == kKernSuccess);
    CHECK(endpoint_call(t, pid, g, l4_buf, 192).kr == kKernInvalidArgument);
    CHECK(endpoint_call(t, pid, g, l4_buf, 193).kr == kKernInvalidArgument);
    t.pid_exit(pid);
    auto st = rt.stats();
    CHECK(st.domains == 0 && st.services == 0 && st.active_services == 0);
  }

  // --- F. isolation across domains and across conclaves ----------------------
  {
    Runtime rt;
    rt.set_conclave_backend(ok_backend, nullptr);
    Trap88 t(rt);
    t.set_exclave_boot_state(true, true);
    FakeGuest ga, gb;
    const uint64_t name_buf = kBase + 0x100;
    const uint64_t l4_buf = kBase + 0x400;
    auto decl = rt.declare_static_conclave("test.conclave.iso");
    CHECK(decl);
    CHECK(rt.declare_static_service("test.conclave.iso", "test.service.iso", xor_handler) == Error::Ok);
    const uint32_t pida = 110, pidb = 111;
    t.note_spawn_conclave(pida, "test.conclave.iso");
    t.note_spawn_conclave(pidb, "test.conclave.iso");
    CHECK(t.resolve_spawn_binding(pida) == kKernSuccess);
    CHECK(t.resolve_spawn_binding(pidb) == kKernSuccess);
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pida, ga).kr == kKernSuccess);
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pidb, gb).kr == kKernSuccess);
    auto la = lookup(t, pida, ga, name_buf, "test.service.iso");
    auto lb = lookup(t, pidb, gb, name_buf, "test.service.iso");
    CHECK(la.ok() && lb.ok());
    CHECK(la.id == 1 && lb.id == 1);  // per-domain resource ids
    CHECK(endpoint_call(t, pida, ga, l4_buf, 1).kr == kKernSuccess);
    CHECK(endpoint_call(t, pidb, gb, l4_buf, 1).kr == kKernSuccess);

    // A dynamic service registered only in pid A's domain is invisible to B.
    Actor actor_a = t.actor_for(pida);
    Handle conc_a = t.conclave_for(pida);
    auto reg = rt.service_register(actor_a, conc_a, "test.service.priv", echo_handler);
    CHECK(reg);
    auto si = rt.service_info(actor_a, reg.value);
    CHECK(si && si.value.resource_id == 2);
    CHECK(lookup(t, pida, ga, name_buf, "test.service.priv").ok());
    CHECK(lookup(t, pidb, gb, name_buf, "test.service.priv").out.kr == kKernNotFound);
    CHECK(endpoint_call(t, pidb, gb, l4_buf, 2).kr == kKernInvalidArgument);

    // Within one domain: a second conclave's service is not visible to the
    // task bound to the first conclave, and vice versa (task owns one).
    auto conc2 = rt.conclave_create(actor_a);
    CHECK(conc2);
    CHECK(rt.conclave_start(actor_a, conc2.value) == Error::Ok);
    auto reg2 = rt.service_register(actor_a, conc2.value, "test.service.second", echo_handler);
    CHECK(reg2);
    auto si2 = rt.service_info(actor_a, reg2.value);
    CHECK(si2 && si2.value.resource_id == 3);
    CHECK(lookup(t, pida, ga, name_buf, "test.service.second").out.kr == kKernNotFound);
    CHECK(endpoint_call(t, pida, ga, l4_buf, 3).kr == kKernInvalidArgument);
    // Stopping A's conclave does not disturb B.
    CHECK(rt.conclave_stop(actor_a, conc_a) == Error::Ok);
    CHECK(lookup(t, pida, ga, name_buf, "test.service.iso").out.kr == kKernNotFound);
    CHECK(endpoint_call(t, pida, ga, l4_buf, 1).kr == kKernInvalidArgument);
    CHECK(endpoint_call(t, pidb, gb, l4_buf, 1).kr == kKernSuccess);
    CHECK(lookup(t, pidb, gb, name_buf, "test.service.iso").ok());
    t.pid_exit(pida);
    t.pid_exit(pidb);
    CHECK(rt.stats().domains == 0 && rt.stats().services == 0);
  }

  // --- G. handler failure maps to a kernel error, not success ----------------
  {
    Runtime rt;
    rt.set_conclave_backend(ok_backend, nullptr);
    Trap88 t(rt);
    t.set_exclave_boot_state(true, true);
    FakeGuest g;
    const uint64_t name_buf = kBase + 0x100;
    const uint64_t l4_buf = kBase + 0x400;
    CHECK(rt.declare_static_conclave("test.conclave.fail"));
    CHECK(rt.declare_static_service("test.conclave.fail", "test.service.deny", fail_handler) == Error::Ok);
    t.note_spawn_conclave(120, "test.conclave.fail");
    CHECK(t.resolve_spawn_binding(120) == kKernSuccess);
    CHECK(Call{}.with(kSelLaunchConclave).run(t, 120, g).kr == kKernSuccess);
    auto l = lookup(t, 120, g, name_buf, "test.service.deny");
    CHECK(l.ok() && l.id == 1);
    auto out = endpoint_call(t, 120, g, l4_buf, 1);
    CHECK(out.kr == kKernDenied);  // PermissionDenied -> KERN_DENIED, never 0
    t.pid_exit(120);
    CHECK(rt.stats().domains == 0);
  }

  // --- H. concurrency: independent pids on separate threads -----------------
  {
    Runtime rt;
    rt.set_conclave_backend(ok_backend, nullptr);
    CHECK(rt.declare_static_conclave("test.conclave.par"));
    CHECK(rt.declare_static_service("test.conclave.par", "test.service.par", xor_handler) == Error::Ok);
    Trap88 t(rt);
    t.set_exclave_boot_state(true, true);
    constexpr int kThreads = 4, kIters = 25;
    std::atomic<int> ok{0};
    std::vector<std::thread> th;
    for (int i = 0; i < kThreads; i++) {
      th.emplace_back([&, i] {
        FakeGuest g;
        const uint32_t pid = 200 + static_cast<uint32_t>(i);
        const uint64_t name_buf = kBase + 0x100;
        const uint64_t l4_buf = kBase + 0x400;
        t.note_spawn_conclave(pid, "test.conclave.par");
        if (t.resolve_spawn_binding(pid) != kKernSuccess) return;
        if (Call{}.with(kSelLaunchConclave).run(t, pid, g).kr != kKernSuccess) return;
        for (int n = 0; n < kIters; n++) {
          auto l = lookup(t, pid, g, name_buf, "test.service.par");
          if (l.ok() && l.id == 1) ok++;
          if (endpoint_call(t, pid, g, l4_buf, 1).kr == kKernSuccess) ok++;
        }
        t.pid_exit(pid);
      });
    }
    for (auto& x : th) x.join();
    CHECK(ok.load() == kThreads * kIters * 2);
    auto s = t.stats();
    CHECK(s.conclaves_attached == kThreads);
    CHECK(s.domains_created == kThreads && s.domains_destroyed == kThreads);
    CHECK(s.bindings_resolved == kThreads);
    auto st = rt.stats();
    CHECK(st.domains == 0 && st.conclaves == 0 && st.services == 0);
  }

  // --- I. production-shaped static declarations (same names as kernel_glue) --
  // Declared conclave -> Bound -> software backend launch -> active static
  // service -> lookup -> endpoint_call reaches the handler; the handler records
  // the request and answers NOT_SUPPORTED (no fake reply).
  {
    Runtime rt;
    CHECK(rt.declare_static_conclave("com.apple.backboardd.conclave"));
    CHECK(rt.declare_static_service("com.apple.backboardd.conclave", "com.apple.backboardd.SILManager",
                                    record_unsupported_handler, nullptr) == Error::Ok);
    rt.set_conclave_backend(ok_backend, nullptr);
    Trap88 t(rt);
    t.set_exclave_boot_state(true, true);
    FakeGuest g;
    const uint64_t name_buf = kBase + 0x100;
    const uint64_t l4_buf = kBase + 0x400;
    const uint32_t pid = 300;
    t.note_spawn_conclave(pid, "com.apple.backboardd.conclave");
    CHECK(t.resolve_spawn_binding(pid) == kKernSuccess);
    CHECK(t.binding_info(pid).binding == BindingState::Bound);
    // A second generation of the same pid (pid reuse) starts clean.
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pid, g).kr == kKernSuccess);
    CHECK(t.binding_info(pid).active_services == 1);
    auto l = lookup(t, pid, g, name_buf, "com.apple.backboardd.SILManager");
    CHECK(l.ok() && l.id == 1);
    for (size_t i = 0; i < kL4IpcBufferSize; i++) g.mem[l4_buf - kBase + i] = static_cast<uint8_t>(i);
    auto out = endpoint_call(t, pid, g, l4_buf, l.id);
    CHECK(out.kr == kKernNotSupported);
    CHECK(std::strstr(out.note, "service handler error") != nullptr);
    CHECK(g_record_calls == 1 && g_record_size == kL4IpcBufferSize);
    CHECK(g_record_req.size() == kL4IpcBufferSize && g_record_req[5] == 5 && g_record_req[511] == 0xff);
    t.pid_exit(pid);
    CHECK(t.stats().bindings_resolved == 1 && t.stats().conclaves_attached == 1);
    CHECK(rt.stats().domains == 0 && rt.stats().conclaves == 0);
  }

  // --- J. fork boundary (1269) ----------------------------------------------
  // Every guest process is a host fork() (fork_guest) with its own
  // copy-on-write copy of the dispatcher. A binding resolved in the parent's
  // copy AFTER the fork is invisible in the child's copy, and trap 88 is
  // answered by the child's copy. proc.cpp therefore records the spawn request
  // before fork_guest() and resolves it in the child/exec process itself.
  // Emulated here with a real fork: the child binds its own copy and can
  // launch, while the parent's copy stays Requested and still denies.
  {
    Runtime rt;
    CHECK(rt.declare_static_conclave("test.conclave.fork"));
    rt.set_conclave_backend(ok_backend, nullptr);
    Trap88 t(rt);
    t.set_exclave_boot_state(true, true);
    FakeGuest g;
    const uint32_t pid = 400;
    t.note_spawn_conclave(pid, "test.conclave.fork");
    CHECK(t.binding_info(pid).binding == BindingState::Requested);
    std::fflush(nullptr);
    pid_t child = ::fork();
    if (child == 0) {
      bool ok = t.resolve_spawn_binding(pid) == kKernSuccess &&
                t.binding_info(pid).binding == BindingState::Bound &&
                Call{}.with(kSelLaunchConclave).run(t, pid, g).kr == kKernSuccess;
      ::_exit(ok ? 0 : 1);
    }
    CHECK(child > 0);
    int st = 0;
    CHECK(::waitpid(child, &st, 0) == child);
    CHECK(WIFEXITED(st) && WEXITSTATUS(st) == 0);
    // Parent's copy was never bound: still only Requested, trap88 still denies.
    CHECK(t.binding_info(pid).binding == BindingState::Requested);
    CHECK(!t.binding_info(pid).has_conclave);
    CHECK(Call{}.with(kSelLaunchConclave).run(t, pid, g).kr == kKernDenied);
    t.pid_exit(pid);
  }

  std::printf("trap88 integration test: %d checks, %d failed\n", g_checks, g_failed);
  return g_failed ? 1 : 0;
}