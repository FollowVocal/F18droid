// SPDX-License-Identifier: GPL-3.0-or-later
// Host integration tests for the trap 88 dispatcher (production source) with a
// fake guest address space standing in for the kernel's copyin/copyout.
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

// Writes a NUL-terminated name into the guest region at base+offset.
void put_name(FakeGuest& g, uint64_t addr, const std::string& name, char fill = 0) {
  const size_t off = static_cast<size_t>(addr - kBase);
  std::memset(g.mem.data() + off, fill, 0x98);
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
};

}  // namespace

int main() {
  // --- launch_conclave: honest failure, argument validation ----------------
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    Call c;
    c.a[1] = kSelLaunchConclave;
    auto out = c.run(t, 77, g);
    CHECK(out.kr == 5);
    CHECK(std::strstr(out.note, "no conclave execution backend") != nullptr);
    // Non-zero reserved arguments are rejected before any object is created.
    Call bad = c;
    bad.a[3] = 1;
    CHECK(bad.run(t, 77, g).kr == 4);
    auto s = t.stats();
    CHECK(s.calls == 2 && s.conclave_launch_failed == 1 && s.invalid == 1);
    auto st = rt.stats();
    CHECK(st.domains == 1 && st.tasks == 1 && st.conclaves == 0);  // no leaked objects
    // A backend that claims success still does not turn this into a launch:
    // the kernel has no thread/context to run in the Conclave.
    rt.set_conclave_backend(ok_backend, nullptr);
    auto out2 = c.run(t, 78, g);
    CHECK(out2.kr == 5);
    CHECK(std::strstr(out2.note, "execution context") != nullptr);
    CHECK(rt.stats().conclaves == 0 && rt.stats().running_conclaves == 0);
  }

  // --- lookup_service: struct contract, not-found, found --------------------
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    const uint64_t buf = kBase + 0x100;
    auto lookup = [&](std::string name, uint64_t a2, uint64_t a3, uint64_t a4, bool writable) {
      put_name(g, buf, name);
      g.writable = writable;
      Call c;
      c.a[1] = kSelLookupService;
      c.a[2] = a2;
      c.a[3] = a3;
      c.a[4] = a4;
      return c.run(t, 10, g);
    };
    auto miss = lookup("com.apple.backboardd.SILServer", 0, buf, 0x98, true);
    CHECK(miss.kr == 5);  // not registered
    CHECK(miss.detail == "com.apple.backboardd.SILServer");  // R3: kernel log shows the name asked for
    CHECK(lookup("com.apple.backboardd.SILServer", 0, buf, 0x90, true).kr == 4);  // wrong struct size
    CHECK(lookup("com.apple.backboardd.SILServer", 1, buf, 0x98, true).kr == 4);  // reserved arg
    CHECK(lookup("com.apple.backboardd.SILServer", 0, 0, 0x98, true).kr == 4);    // null pointer
    CHECK(lookup("", 0, buf, 0x98, true).kr == 4);                                // empty name
    // Unterminated name (all nonzero across the 0x80-byte name field).
    {
      std::memset(g.mem.data() + 0x100, 'A', 0x98);
      Call c;
      c.a[1] = kSelLookupService;
      c.a[3] = buf;
      c.a[4] = 0x98;
      CHECK(c.run(t, 10, g).kr == 4);
    }
    // Pointer outside the guest region.
    {
      put_name(g, buf, "com.apple.x");
      Call c;
      c.a[1] = kSelLookupService;
      c.a[3] = kBase + kRegion - 8;  // struct extends past the mapped region
      c.a[4] = 0x98;
      CHECK(c.run(t, 10, g).kr == 4);
    }
    // Register the service in the pid's own isolation domain and look it up.
    rt.set_conclave_backend(ok_backend, nullptr);
    Actor actor = t.actor_for(10);
    CHECK(actor.domain.id != 0);
    auto conc = rt.conclave_create(actor);
    CHECK(conc);
    CHECK(rt.conclave_start(actor, conc.value) == Error::Ok);
    auto reg = rt.service_register(actor, conc.value, "com.apple.backboardd.SILServer", echo_handler);
    CHECK(reg);
    auto ok = lookup("com.apple.backboardd.SILServer", 0, buf, 0x98, true);
    CHECK(ok.kr == 0);
    CHECK(ok.detail == "com.apple.backboardd.SILServer");
    const uint64_t ref1 = get_u64(g, buf + 0x88);
    CHECK(ref1 != 0 && ref1 != reg.value.id);  // a fresh lookup reference, not the registration
    // Lookup again yields another distinct reference handle.
    auto ok2 = lookup("com.apple.backboardd.SILServer", 0, buf, 0x98, true);
    CHECK(ok2.kr == 0 && get_u64(g, buf + 0x88) != ref1 && get_u64(g, buf + 0x88) != reg.value.id);
    // Output buffer not writable: fails and releases the reference it took.
    auto before_refs = rt.stats().service_refs;
    CHECK(lookup("com.apple.backboardd.SILServer", 0, buf, 0x98, false).kr == 4);
    CHECK(rt.stats().service_refs == before_refs);
    // Another pid's domain does not see pid 10's registry.
    {
      Call c;
      c.a[1] = kSelLookupService;
      put_name(g, buf, "com.apple.backboardd.SILServer");
      c.a[3] = buf;
      c.a[4] = 0x98;
      CHECK(c.run(t, 11, g).kr == 5);
    }
    // Revoke: lookups fail honestly again.
    CHECK(rt.service_unregister(actor, reg.value) == Error::Ok);
    CHECK(lookup("com.apple.backboardd.SILServer", 0, buf, 0x98, true).kr == 5);
    CHECK(t.stats().looked_up_found == 2);
  }

  // --- notification_create: object per call, ids at +0x90 ------------------
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    const uint64_t buf = kBase + 0x200;
    auto create = [&](std::string name, uint64_t a3, uint64_t a4, bool writable) {
      put_name(g, buf, name);
      g.writable = writable;
      Call c;
      c.a[1] = kSelNotificationCreate;
      c.a[3] = a3;
      c.a[4] = a4;
      return c.run(t, 20, g);
    };
    CHECK(create("com.apple.indicator", buf, 0x98, true).kr == 0);
    const uint32_t id1 = get_u32(g, buf + 0x90);
    CHECK(id1 != 0);
    CHECK(create("com.apple.indicator", buf, 0x98, true).kr == 0);
    const uint32_t id2 = get_u32(g, buf + 0x90);
    CHECK(id2 != 0 && id2 != id1);
    CHECK(create("com.apple.indicator", buf, 0x90, true).kr == 4);  // wrong size
    CHECK(create("", buf, 0x98, true).kr == 4);
    CHECK(create("com.apple.indicator", 0, 0x98, true).kr == 4);
    CHECK(create("com.apple.indicator", buf, 0x98, false).kr == 4);  // copyout failure
    auto st = rt.stats();
    CHECK(st.notifications == 2);  // the unwritable call released its object
    CHECK(t.stats().notifications_created == 2);
    // The created objects live in the pid's domain and disappear with it.
    auto dom = t.domain_for(20);
    CHECK(dom.id != 0);
    t.pid_exit(20);
    CHECK(rt.stats(dom).error == Error::CrossDomain);
    CHECK(rt.stats().notifications == 0 && rt.stats().domains == 0);
  }

  // --- endpoint_call / boot / unsupported selectors -------------------------
  {
    Runtime rt;
    Trap88 t(rt);
    FakeGuest g;
    Call c;
    c.a[1] = kSelEndpointCall;
    c.a[4] = 0x200;
    auto out = c.run(t, 30, g);
    CHECK(out.kr == 46);
    CHECK(std::strstr(out.note, "transport not implemented") != nullptr);
    c.a[4] = 0x100;
    CHECK(c.run(t, 30, g).kr == 4);
    c.a[4] = 0x200;
    c.a[1] = kSelBoot;
    CHECK(c.run(t, 30, g).kr == 46);
    for (uint64_t sel : {0x0ull, 0x02000000ull, 0x03000000ull, 0x04000000ull, 0x08000000ull,
                         0x09000000ull, 0x0a000000ull, 0x0b000000ull, 0x0c000000ull, 0x0d000000ull,
                         0x0f000000ull}) {
      Call u;
      u.a[1] = sel;
      auto r = u.run(t, 31, g);
      CHECK(r.kr == 46);
    }
    auto s = t.stats();
    CHECK(s.handled == 0 && s.looked_up_found == 0 && s.notifications_created == 0);
    CHECK(s.not_supported == 13 && s.invalid == 1);  // 11 unknown + boot + endpoint_call
  }

  // --- concurrency: independent pids on separate threads --------------------
  {
    Runtime rt;
    Trap88 t(rt);
    constexpr int kThreads = 4, kIters = 50;
    std::atomic<int> ok{0};
    std::thread th[kThreads];
    for (int i = 0; i < kThreads; i++) {
      th[i] = std::thread([&, i] {
        FakeGuest g;
        const uint32_t pid = 100 + static_cast<uint32_t>(i);
        const uint64_t buf = kBase + 0x80;
        for (int n = 0; n < kIters; n++) {
          put_name(g, buf, "com.apple.concurrent");
          Call c;
          c.a[1] = kSelNotificationCreate;
          c.a[3] = buf;
          c.a[4] = 0x98;
          if (c.run(t, pid, g).kr == 0 && get_u32(g, buf + 0x90) != 0) ok++;
          Call l;
          l.a[1] = kSelLookupService;
          put_name(g, buf, "svc.does.not.exist");
          l.a[3] = buf;
          l.a[4] = 0x98;
          if (l.run(t, pid, g).kr == 5) ok++;
        }
        t.pid_exit(pid);
      });
    }
    for (auto& x : th) x.join();
    CHECK(ok.load() == kThreads * kIters * 2);
    auto s = t.stats();
    CHECK(s.domains_created == kThreads && s.domains_destroyed == kThreads);
    CHECK(s.notifications_created == static_cast<uint64_t>(kThreads * kIters));
    auto st = rt.stats();
    CHECK(st.domains == 0 && st.notifications == 0 && st.objects_destroyed >=
                                                          static_cast<uint64_t>(kThreads * kIters));
  }

  std::printf("trap88 integration test: %d checks, %d failed\n", g_checks, g_failed);
  return g_failed ? 1 : 0;
}