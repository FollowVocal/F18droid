// SPDX-License-Identifier: GPL-3.0-or-later
// Host integration tests for the trap 88 dispatcher (production source) with a
// fake guest address space standing in for the kernel's copyin/copyout.
//
// FIX-08.19: expectations follow XNU xnu-11417.140.69 _exclaves_ctl_trap:
//   flags != 0 -> 4; BOOT handled first; unbound task -> 53; EXCLAVECORE /
//   EXCLAVEKIT boot wait -> 46; then per-op switch (launch starts the bound
//   conclave, lookup returns the service id or 56, default -> 4, ...).
#include "trap88.h"

#include <atomic>
#include <cstdio>
#include <cstring>
#include <string>
#include <thread>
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
constexpr size_t kRegion = 0x1000;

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

Error ok_backend(void*, Handle, bool) { return Error::Ok; }
Error echo_handler(void*, std::span<const uint8_t> req, Bytes& reply) {
  reply.assign(req.begin(), req.end());
  return Error::Ok;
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
}  // namespace

int main() {
  // --- A. production shape: no attached conclave, no boot -------------------
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    const uint64_t buf = kBase + 0x100;
    // Flags (low 24 bits of operation_and_flags) are checked before anything.
    for (uint64_t sel : {kSelLaunchConclave, kSelLookupService, kSelEndpointCall}) {
      Call c;
      c.a[1] = sel | 1;
      CHECK(c.run(t, 50, g).kr == kKernInvalidArgument);
    }
    // Unbound task: every non-BOOT op is KERN_DENIED before the op switch,
    // and nothing is created in the runtime (no lazy per-PID domain).
    for (uint64_t sel : {kSelLaunchConclave, kSelLookupService, kSelEndpointCall,
                         0x02000000ull, 0x03000000ull, 0x08000000ull, 0x0a000000ull,
                         0x0f000000ull, 0x00000000ull}) {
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

  // --- B. attached conclave: bind rules, boot gates, non-destructive launch --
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

  // --- C. post-boot contract: lookup, endpoint_call, notification ------------
  {
    Runtime rt;
    rt.set_conclave_backend(ok_backend, nullptr);
    Trap88 t(rt);
    t.set_exclave_boot_state(true, true);
    FakeGuest g;
    const uint32_t pid = 70;
    const uint64_t buf = kBase + 0x200;
    Actor actor = t.ensure_actor(pid);
    auto conc = rt.conclave_create(actor);
    CHECK(conc);
    CHECK(t.attach_conclave(pid, conc.value) == kKernSuccess);
    CHECK(rt.conclave_start(actor, conc.value) == Error::Ok);
    auto reg = rt.service_register(actor, conc.value, "com.apple.backboardd.SILManager", echo_handler);
    CHECK(reg);
    const uint64_t svc_id = reg.value.id;

    // --- lookup_service ---
    auto lookup = [&](const std::string& name, uint64_t a0, uint64_t a2, uint64_t a3, uint64_t a4,
                      uint64_t a5, bool writable) {
      put_name(g, buf, name);
      g.writable = writable;
      Call c;
      c.a[1] = kSelLookupService;
      c.a[0] = a0;
      c.a[2] = a2;
      c.a[3] = a3;
      c.a[4] = a4;
      c.a[5] = a5;
      return c.run(t, pid, g);
    };
    auto before_refs = rt.stats().service_refs;
    auto hit = lookup("com.apple.backboardd.SILManager", 0, 0, buf, 0x98, 0, true);
    CHECK(hit.kr == kKernSuccess);
    CHECK(hit.detail == "com.apple.backboardd.SILManager");
    CHECK(get_u64(g, buf + 0x88) == svc_id);  // service resource id, not a lookup reference
    CHECK(get_u32(g, buf + 0x90) == 0);       // r_port = MACH_PORT_NULL
    CHECK(rt.stats().service_refs == before_refs);
    // identifier / size2 are not inspected by native lookup_services.
    CHECK(lookup("com.apple.backboardd.SILManager", 0, 7, buf, 0x98, 0, true).kr == kKernSuccess);
    // Name arguments and struct checks.
    CHECK(lookup("com.apple.backboardd.SILManager", 1, 0, buf, 0x98, 0, true).kr ==
          kKernInvalidCapability);  // a0 != NULL
    CHECK(lookup("com.apple.backboardd.SILManager", 0, 0, buf, 0x90, 0, true).kr ==
          kKernInvalidArgument);  // wrong size
    CHECK(lookup("com.apple.backboardd.SILManager", 0, 0, 0, 0x98, 0, true).kr ==
          kKernInvalidArgument);  // null buffer
    CHECK(lookup("com.apple.backboardd.SILManager", 0, 0, kBase + kRegion - 8, 0x98, 0, true).kr ==
          kKernInvalidArgument);  // unreadable buffer
    {
      std::memset(g.mem.data() + 0x200, 'A', 0x98);
      Call c;
      c.a[1] = kSelLookupService;
      c.a[3] = buf;
      c.a[4] = 0x98;
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);  // unterminated name
    }
    auto miss = lookup("com.apple.backboardd.SILServer", 0, 0, buf, 0x98, 0, true);
    CHECK(miss.kr == kKernNotFound);  // 56, not 5
    CHECK(miss.detail == "com.apple.backboardd.SILServer");
    CHECK(lookup("", 0, 0, buf, 0x98, 0, true).kr == kKernNotFound);  // empty -> not found
    // copyout failure: KERN_INVALID_ADDRESS, no leaked references.
    CHECK(lookup("com.apple.backboardd.SILManager", 0, 0, buf, 0x98, 0, false).kr ==
          kKernInvalidAddress);
    CHECK(rt.stats().service_refs == before_refs);
    // A service of ANOTHER conclave in the same runtime is not visible.
    {
      auto conc2 = rt.conclave_create(actor);
      CHECK(conc2);
      CHECK(rt.conclave_start(actor, conc2.value) == Error::Ok);
      auto reg2 = rt.service_register(actor, conc2.value, "com.apple.other.service", echo_handler);
      CHECK(reg2);
      CHECK(lookup("com.apple.other.service", 0, 0, buf, 0x98, 0, true).kr == kKernNotFound);
      CHECK(rt.service_unregister(actor, reg2.value) == Error::Ok);
    }
    // An unbound pid gets DENIED even with boot state set.
    {
      Call c = Call{}.with(kSelLookupService);
      c.a[3] = buf;
      c.a[4] = 0x98;
      put_name(g, buf, "com.apple.backboardd.SILManager");
      CHECK(c.run(t, 71, g).kr == kKernDenied);
    }
    // r_type at +0x80 is left untouched by lookup.
    {
      std::memset(g.mem.data() + 0x200, 0, 0x98);
      std::memcpy(g.mem.data() + 0x200, "com.apple.backboardd.SILManager", 32);
      for (int i = 0x80; i < 0x88; i++) g.mem[0x200 + i] = static_cast<uint8_t>(0xa5);
      Call c;
      c.a[1] = kSelLookupService;
      c.a[3] = buf;
      c.a[4] = 0x98;
      CHECK(c.run(t, pid, g).kr == kKernSuccess);
      bool preserved = true;
      for (int i = 0x80; i < 0x88; i++)
        if (g.mem[0x200 + i] != 0xa5) preserved = false;
      CHECK(preserved);
    }

    // --- endpoint_call ---
    {
      Call c;
      c.a[1] = kSelEndpointCall;
      c.a[3] = buf;
      c.a[4] = 0x200;
      c.a[2] = svc_id;
      CHECK(c.run(t, pid, g).kr == kKernNotSupported);  // passes has_service, no transport
      CHECK(t.stats().endpoint_calls == 1);
      c.a[0] = 0x55;
      CHECK(c.run(t, pid, g).kr == kKernInvalidCapability);
      c.a[0] = 0;
      c.a[4] = 0x100;
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      c.a[4] = 0x200;
      c.a[3] = 0;
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      c.a[3] = buf;
      c.a[2] = 192;  // CONCLAVE_SERVICE_MAX
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      c.a[2] = 77;  // in range but not a service of this conclave
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      c.a[2] = svc_id;
      c.a[3] = kBase + kRegion - 16;  // 0x200 buffer not readable
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      CHECK(t.stats().endpoint_calls == 1);
    }

    // --- notification resource lookup (op 14) ---
    {
      Call c;
      c.a[1] = kSelNotificationCreate;
      c.a[3] = buf;
      c.a[4] = 0x98;
      put_name(g, buf, "com.apple.indicator");
      auto out = c.run(t, pid, g);
      CHECK(out.kr == kKernNotSupported);  // no Mach port creation
      CHECK(std::strstr(out.note, "Mach port creation") != nullptr);
      c.a[0] = 0x99;  // native does not inspect a[0] for this op
      CHECK(c.run(t, pid, g).kr == kKernNotSupported);
      c.a[0] = 0;
      c.a[4] = 0x90;
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      c.a[4] = 0x98;
      c.a[3] = 0;
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      c.a[3] = buf;
      std::memset(g.mem.data() + 0x200, 'B', 0x98);
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);
      CHECK(rt.stats().notifications == 0);  // no object created, no bogus success
    }

    // --- default op ---
    {
      Call c;
      c.a[1] = 0x02000000ull;  // NAMED_BUFFER_CREATE is not implemented
      CHECK(c.run(t, pid, g).kr == kKernInvalidArgument);  // native default: 4
    }

    // --- revoke ---
    CHECK(rt.service_unregister(actor, reg.value) == Error::Ok);
    CHECK(lookup("com.apple.backboardd.SILManager", 0, 0, buf, 0x98, 0, true).kr == kKernNotFound);
    CHECK(t.stats().looked_up_found == 3);
    t.pid_exit(pid);
    CHECK(rt.stats().domains == 0 && rt.stats().conclaves == 0);
  }

  // --- D. posix_spawn conclave_id diagnostics -------------------------------
  {
    Runtime rt;
    Trap88 t(rt);
    CHECK(t.requested_conclave_id(90).empty());
    t.note_spawn_conclave(90, "com.apple.backboardd");
    CHECK(t.requested_conclave_id(90) == "com.apple.backboardd");
    CHECK(t.stats().spawn_conclave_requests == 1);
    std::string long_id(200, 'x');
    t.note_spawn_conclave(91, long_id);
    CHECK(t.requested_conclave_id(91).size() == kMaxConclaveName - 1);
    // Recording an id does not bind anything: the task still has no conclave.
    FakeGuest g;
    Call c = Call{}.with(kSelLaunchConclave);
    CHECK(c.run(t, 90, g).kr == kKernDenied);
    CHECK(t.conclave_for(90).id == 0);
    t.pid_exit(90);
    CHECK(t.requested_conclave_id(90).empty());
  }

  // --- E. concurrency: independent pids on separate threads -----------------
  {
    Runtime rt;
    Trap88 t(rt);
    constexpr int kThreads = 4, kIters = 50;
    std::atomic<int> ok{0};
    std::thread th[kThreads];
    for (int i = 0; i < kThreads; i++) {
      th[i] = std::thread([&, i] {
        FakeGuest g;
        const uint32_t pid = 200 + static_cast<uint32_t>(i);
        const uint64_t buf = kBase + 0x80;
        Actor actor = t.ensure_actor(pid);
        auto conc = rt.conclave_create(actor);
        if (!conc || t.attach_conclave(pid, conc.value) != kKernSuccess) return;
        for (int n = 0; n < kIters; n++) {
          put_name(g, buf, "svc.does.not.exist");
          Call l;
          l.a[1] = kSelLookupService;
          l.a[3] = buf;
          l.a[4] = 0x98;
          if (l.run(t, pid, g).kr == kKernNotSupported) ok++;  // EXCLAVECORE gate (46)
          t.note_spawn_conclave(pid, "id");
          if (t.requested_conclave_id(pid) == "id") ok++;
        }
        t.pid_exit(pid);
      });
    }
    for (auto& x : th) x.join();
    CHECK(ok.load() == kThreads * kIters * 2);
    auto s = t.stats();
    CHECK(s.conclaves_attached == kThreads);
    CHECK(s.domains_created == kThreads && s.domains_destroyed == kThreads);
    auto st = rt.stats();
    CHECK(st.domains == 0 && st.conclaves == 0);
  }

  std::printf("trap88 integration test: %d checks, %d failed\n", g_checks, g_failed);
  return g_failed ? 1 : 0;
}