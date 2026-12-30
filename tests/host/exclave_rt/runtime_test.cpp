// SPDX-License-Identifier: GPL-3.0-or-later
// Host behaviour tests for kernel/exclave_rt (production runtime sources).
#include "runtime.h"

#include <atomic>
#include <cstdio>
#include <cstring>
#include <thread>

using namespace idroid::exclave_rt;

static int g_failed = 0;
static int g_checks = 0;
#define CHECK(cond)                                                          \
  do {                                                                       \
    g_checks++;                                                              \
    if (!(cond)) {                                                           \
      std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);            \
      g_failed++;                                                            \
    }                                                                        \
  } while (0)

namespace {
struct BackendState {
  int starts{};
  int stops{};
};
Error software_backend(void* ctx, Handle, bool start) {
  auto* s = static_cast<BackendState*>(ctx);
  if (start) s->starts++;
  else s->stops++;
  return Error::Ok;
}
Error failing_backend(void*, Handle, bool) { return Error::Exhausted; }

Error echo_handler(void*, std::span<const uint8_t> req, Bytes& reply) {
  reply.assign(req.begin(), req.end());
  for (auto& b : reply) b = static_cast<uint8_t>(b ^ 0x5a);
  return Error::Ok;
}
Error reject_handler(void*, std::span<const uint8_t> req, Bytes& reply) {
  if (!req.empty() && req[0] == 'E') return Error::PermissionDenied;
  reply = {1, 2, 3};
  return Error::Ok;
}
Error big_handler(void*, std::span<const uint8_t>, Bytes& reply) {
  reply.assign(1024, 7);
  return Error::Ok;
}

struct Rig {
  Runtime rt;
  BackendState backend;
  Handle dom, dom2;
  Actor a, b, c;
  Handle conc;
  Rig() {
    rt.set_conclave_backend(software_backend, &backend);
    dom = rt.create_domain().value;
    dom2 = rt.create_domain().value;
    a = rt.create_task(dom).value;
    b = rt.create_task(dom).value;
    c = rt.create_task(dom2).value;
    conc = rt.conclave_create(a).value;
    rt.conclave_start(a, conc);
  }
  Handle service(const char* name, Handler h = echo_handler, void* ctx = nullptr) {
    return rt.service_register(a, conc, name, h, ctx).value;
  }
  Handle client(Actor x, const char* name, uint32_t rts = rights::kSend | rights::kManage) {
    return rt.service_lookup(x, name, rts).value;
  }
};

void test_domains_and_tasks() {
  Runtime rt;
  auto d1 = rt.create_domain();
  auto d2 = rt.create_domain();
  CHECK(d1 && d2 && d1.value != d2.value);
  CHECK(d1.value.gen != d2.value.gen);
  auto t1 = rt.create_task(d1.value);
  auto t2 = rt.create_task(d2.value);
  CHECK(t1 && t2);
  // A task of one domain is not a valid actor in another domain.
  Actor forged{d2.value, t1.value.task};  // task of another domain generation
  auto r = rt.conclave_create(forged);
  CHECK(!r && r.error == Error::StaleHandle);
  Actor crossed{d1.value, t2.value.task};  // right domain, foreign task id/generation
  auto r2 = rt.conclave_create(crossed);
  CHECK(!r2 && r2.error == Error::StaleHandle);
  // A foreign domain handle is rejected for lookup/destroy too.
  CHECK(rt.destroy_domain(t2.value.domain) == Error::Ok);
  CHECK(rt.destroy_domain(t2.value.domain) == Error::CrossDomain);
  CHECK(rt.exit_task(t2.value) == Error::CrossDomain);
  auto t3 = rt.create_task(d2.value);  // destroyed domain: new generation required
  CHECK(!t3 && t3.error == Error::CrossDomain);
  // Limits: domains bounded.
  Runtime small((Limits{.domains = 1, .objects_per_domain = 100}));
  CHECK(small.create_domain());
  auto x = small.create_domain();
  CHECK(!x && x.error == Error::Exhausted);
}

void test_conclave_lifecycle() {
  Runtime rt;
  auto d = rt.create_domain().value;
  auto t = rt.create_task(d).value;
  auto c = rt.conclave_create(t).value;
  // Without an execution backend a start is refused and recorded as Failed.
  CHECK(rt.conclave_start(t, c) == Error::Unsupported);
  auto info = rt.conclave_info(t, c).value;
  CHECK(info.state == ConclaveState::Failed && info.last_error == Error::Unsupported);
  // Failed conclaves cannot run services.
  CHECK(!rt.service_register(t, c, "svc.a", echo_handler));
  // Invalid state transitions.
  CHECK(rt.conclave_destroy(t, c) == Error::Ok);
  auto c2 = rt.conclave_create(t).value;
  CHECK(rt.conclave_stop(t, c2) == Error::Ok);  // Created -> Stopped is legal
  auto info2 = rt.conclave_info(t, c2).value;
  CHECK(info2.state == ConclaveState::Stopped);
  // A backend failure keeps the conclave Failed.
  BackendState bs;
  rt.set_conclave_backend(failing_backend, &bs);
  auto c3 = rt.conclave_create(t).value;
  CHECK(rt.conclave_start(t, c3) == Error::Exhausted);
  CHECK(rt.conclave_info(t, c3).value.state == ConclaveState::Failed);
  // Startup through a backend.
  rt.set_conclave_backend(software_backend, &bs);
  auto c4 = rt.conclave_create(t).value;
  CHECK(rt.conclave_start(t, c4) == Error::Ok);
  CHECK(bs.starts == 1);
  CHECK(rt.conclave_info(t, c4).value.state == ConclaveState::Running);
  CHECK(rt.conclave_start(t, c4) == Error::InvalidState);
  // A running conclave cannot be destroyed before it is stopped.
  CHECK(rt.conclave_destroy(t, c4) == Error::InvalidState);
  CHECK(rt.conclave_stop(t, c4) == Error::Ok);
  CHECK(rt.conclave_stop(t, c4) == Error::Ok);
  CHECK(rt.conclave_destroy(t, c4) == Error::Ok);
  // Stale handle after destroy.
  CHECK(rt.conclave_stop(t, c4) == Error::StaleHandle);
  // Ownership: another task in the same domain cannot drive the owner's conclave.
  auto other = rt.create_task(d).value;
  auto c5 = rt.conclave_create(t).value;
  CHECK(rt.conclave_start(other, c5) == Error::PermissionDenied);
  CHECK(rt.conclave_destroy(other, c5) == Error::PermissionDenied);
  CHECK(rt.conclave_stop(other, c5) == Error::PermissionDenied);
}

void test_registry() {
  Rig r;
  // Register requires a running conclave owned by the caller.
  CHECK(r.rt.service_register(r.b, r.conc, "svc.no", echo_handler).error == Error::PermissionDenied);
  CHECK(r.rt.service_register(r.a, r.conc, "", echo_handler).error == Error::InvalidArgument);
  CHECK(r.rt.service_register(r.a, r.conc, "bad name", echo_handler).error == Error::InvalidArgument);
  CHECK(r.rt.service_register(r.a, r.conc, "svc.x", nullptr).error == Error::InvalidArgument);
  auto s1 = r.service("com.apple.test.SILServer");
  CHECK(s1.id != 0);
  // Duplicate name conflicts while active.
  auto dup = r.rt.service_register(r.a, r.conc, "com.apple.test.SILServer", echo_handler);
  CHECK(!dup && dup.error == Error::Conflict);
  // Lookup from another task in the same domain works; another domain does not see it.
  auto ref = r.rt.service_lookup(r.b, "com.apple.test.SILServer");
  CHECK(ref && ref.value.id != 0);
  auto refc = r.rt.service_lookup(r.c, "com.apple.test.SILServer");
  CHECK(!refc && refc.error == Error::NotFound);
  auto missing = r.rt.service_lookup(r.b, "com.apple.test.NotThere");
  CHECK(!missing && missing.error == Error::NotFound);
  auto sinfo = r.rt.service_info(r.b, ref.value).value;
  CHECK(sinfo.active && sinfo.id == s1);
  // Task a cannot use task b's reference handle.
  CHECK(r.rt.service_info(r.a, ref.value).error == Error::PermissionDenied);
  // Unregister requires Manage right: a send-only reference is rejected.
  auto send_only = r.rt.service_lookup(r.b, "com.apple.test.SILServer", rights::kSend).value;
  CHECK(r.rt.service_unregister(r.b, send_only) == Error::PermissionDenied);
  // Unregistering the owner's registration revokes the service.
  CHECK(r.rt.service_unregister(r.a, s1) == Error::Ok);
  CHECK(!r.rt.service_info(r.b, ref.value).value.active);
  auto after = r.rt.service_lookup(r.b, "com.apple.test.SILServer");
  CHECK(!after && after.error == Error::NotFound);
  // A revoked service name can be registered again.
  auto s2 = r.service("com.apple.test.SILServer");
  CHECK(s2.id != 0 && s2.id != s1.id);
}

void test_endpoint_request_response() {
  Rig r;
  auto own = r.service("svc.echo");  // server-side registration (task a)
  auto cref = r.client(r.b, "svc.echo");
  CHECK(cref.id != 0);
  auto ep = r.rt.endpoint_open(r.b, cref).value;
  Bytes req = {'h', 'e', 'l', 'l', 'o'};
  std::thread server([&] {
    CHECK(r.rt.service_serve_one(r.a, own, std::chrono::milliseconds(20000)) == Error::Ok);
  });
  auto call = r.rt.endpoint_call(r.b, ep, req, std::chrono::milliseconds(20000));
  server.join();
  CHECK(call && call.value.status == Error::Ok);
  CHECK(call.value.payload == Bytes({0x32, 0x3f, 0x36, 0x36, 0x35}));
  // Handler error statuses are propagated as application status, not as transport errors.
  auto own2 = r.service("svc.reject", reject_handler);
  auto ep2 = r.rt.endpoint_open(r.b, r.client(r.b, "svc.reject")).value;
  Bytes bad = {'E'};
  std::thread server2([&] { r.rt.service_serve_one(r.a, own2, std::chrono::milliseconds(20000)); });
  auto call2 = r.rt.endpoint_call(r.b, ep2, bad, std::chrono::milliseconds(20000));
  server2.join();
  CHECK(call2 && call2.value.status == Error::PermissionDenied && call2.value.payload.empty());
  // Oversized request is rejected before it is queued.
  Bytes big(481, 1);
  auto call3 = r.rt.endpoint_call(r.b, ep2, big, std::chrono::milliseconds(10));
  CHECK(!call3 && call3.error == Error::InvalidArgument);
  // Oversized reply is reported as an application error by the server side.
  auto own3 = r.service("svc.big", big_handler);
  auto ep3 = r.rt.endpoint_open(r.b, r.client(r.b, "svc.big")).value;
  std::thread server3([&] { r.rt.service_serve_one(r.a, own3, std::chrono::milliseconds(20000)); });
  auto call4 = r.rt.endpoint_call(r.b, ep3, {}, std::chrono::milliseconds(20000));
  server3.join();
  CHECK(call4 && call4.value.status == Error::InvalidArgument);
  auto ep_info = r.rt.endpoint_info(r.b, ep3).value;
  CHECK(ep_info.state == EndpointState::Open && ep_info.pending == 0 && ep_info.service_active);
  // Closing and releasing.
  CHECK(r.rt.endpoint_close(r.b, ep3) == Error::Ok);
  CHECK(r.rt.endpoint_call(r.b, ep3, {}, std::chrono::milliseconds(10)).error == Error::Exited);
  CHECK(r.rt.endpoint_close(r.b, ep3) == Error::Ok);  // idempotent
  CHECK(r.rt.close_handle(r.b, ep3) == Error::Ok);
  CHECK(r.rt.endpoint_info(r.b, ep3).error == Error::StaleHandle);
  // A send-only reference cannot be used for server-side serving.
  auto send_only = r.rt.service_lookup(r.b, "svc.echo", rights::kSend).value;
  CHECK(r.rt.service_serve_one(r.b, send_only, std::chrono::milliseconds(1)) == Error::PermissionDenied);
  // Opening an endpoint requires the Send right on the reference.
  auto manage_only = r.rt.service_lookup(r.b, "svc.echo", rights::kManage).value;
  CHECK(r.rt.endpoint_open(r.b, manage_only).error == Error::PermissionDenied);
}

void test_endpoint_timeout_close_revoke() {
  {
    Rig r;
    auto own = r.service("svc.slow");
    auto ep = r.rt.endpoint_open(r.b, r.client(r.b, "svc.slow")).value;
    // No server running: the call times out and the abandoned request is not
    // delivered later.
    auto t0 = std::chrono::steady_clock::now();
    auto res = r.rt.endpoint_call(r.b, ep, Bytes{1}, std::chrono::milliseconds(30));
    auto dt = std::chrono::steady_clock::now() - t0;
    CHECK(!res && res.error == Error::Timeout);
    CHECK(dt >= std::chrono::milliseconds(25));
    CHECK(r.rt.service_serve_one(r.a, own, std::chrono::milliseconds(10)) == Error::Timeout);
    CHECK(r.rt.service_info(r.a, own).value.pending == 0);
    CHECK(r.rt.endpoint_info(r.b, ep).value.pending == 0);
  }
  {
    // A blocked caller wakes with Error::Exited when the service is revoked.
    Rig r;
    auto own = r.service("svc.kill");
    auto client = r.client(r.b, "svc.kill");
    auto ep = r.rt.endpoint_open(r.b, client).value;
    Error got = Error::Ok;
    std::thread caller([&] {
      got = r.rt.endpoint_call(r.b, ep, Bytes{9}, std::chrono::seconds(10)).error;
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    CHECK(r.rt.service_unregister(r.a, own) == Error::Ok);
    caller.join();
    CHECK(got == Error::Exited);
    CHECK(r.rt.service_info(r.b, client).value.pending == 0);
  }
  {
    // Closing the endpoint while a call is blocked returns Error::Closed.
    Rig r;
    auto own = r.service("svc.close");
    (void)own;
    auto ep = r.rt.endpoint_open(r.b, r.client(r.b, "svc.close")).value;
    Error got = Error::Ok;
    std::thread caller([&] {
      got = r.rt.endpoint_call(r.b, ep, Bytes{9}, std::chrono::seconds(10)).error;
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    CHECK(r.rt.endpoint_close(r.b, ep) == Error::Ok);
    caller.join();
    CHECK(got == Error::Closed);
    CHECK(r.rt.endpoint_info(r.b, ep).value.pending == 0);
  }
  {
    // Revoking a conclave stops its services and fails pending calls.
    Rig r;
    auto own = r.service("svc.conclave");
    auto ep = r.rt.endpoint_open(r.b, r.client(r.b, "svc.conclave")).value;
    Error got = Error::Ok;
    std::thread caller([&] { got = r.rt.endpoint_call(r.b, ep, Bytes{3}, std::chrono::seconds(10)).error; });
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    CHECK(r.rt.conclave_stop(r.a, r.conc) == Error::Ok);
    caller.join();
    CHECK(got == Error::Exited);
    CHECK(!r.rt.service_info(r.a, own).value.active);
  }
}

void test_concurrent_calls() {
  Rig r;
  auto own = r.service("svc.c1");  // registration handle, task a (has Send|Recv|Manage)
  auto ep = r.rt.endpoint_open(r.b, r.client(r.b, "svc.c1")).value;
  std::atomic<bool> stop{false};
  constexpr int kClients = 4, kPerClient = 40, kServers = 2;
  std::atomic<int> served{0};
  std::thread servers[kServers];
  for (auto& t : servers) {
    t = std::thread([&] {
      while (!stop.load()) {
        const Error e = r.rt.service_serve_one(r.a, own, std::chrono::milliseconds(20));
        if (e == Error::Ok) served++;
        else if (e != Error::Timeout) break;
      }
    });
  }
  std::atomic<int> ok{0};
  std::thread clients[kClients];
  for (int i = 0; i < kClients; i++) {
    clients[i] = std::thread([&, i] {
      for (int j = 0; j < kPerClient; j++) {
        Bytes req = {static_cast<uint8_t>(i), static_cast<uint8_t>(j)};
        auto res = r.rt.endpoint_call(r.b, ep, req, std::chrono::seconds(5));
        if (res && res.value.status == Error::Ok && res.value.payload.size() == 2 &&
            res.value.payload[0] == static_cast<uint8_t>(i ^ 0x5a) &&
            res.value.payload[1] == static_cast<uint8_t>(j ^ 0x5a))
          ok++;
      }
    });
  }
  for (auto& t : clients) t.join();
  stop = true;
  for (auto& t : servers) t.join();
  CHECK(ok.load() == kClients * kPerClient);
  CHECK(r.rt.service_info(r.a, own).value.pending == 0);
  auto st = r.rt.stats();
  CHECK(st.pending_calls == 0);
  CHECK(st.calls >= static_cast<uint64_t>(kClients * kPerClient));
}

void test_buffers() {
  Runtime rt;
  auto d = rt.create_domain().value;
  auto t1 = rt.create_task(d).value;
  auto t2 = rt.create_task(d).value;
  auto d2 = rt.create_domain().value;
  auto foreign = rt.create_task(d2).value;
  auto buf = rt.buffer_create(t1, 64).value;
  CHECK(rt.buffer_size(t1, buf) == 64);
  Bytes data = {1, 2, 3, 4};
  CHECK(rt.buffer_write(t1, buf, 8, data) == Error::Ok);
  auto rd = rt.buffer_read(t1, buf, 8, 4);
  CHECK(rd && rd.value == data);
  // Bounds: past the end, huge offset, and offset overflow.
  CHECK(rt.buffer_write(t1, buf, 61, data) == Error::OutOfBounds);
  CHECK(rt.buffer_write(t1, buf, SIZE_MAX, data) == Error::OutOfBounds);
  CHECK(rt.buffer_read(t1, buf, 64, 0).value.empty());
  CHECK(rt.buffer_read(t1, buf, 65, 0).error == Error::OutOfBounds);
  CHECK(rt.buffer_read(t1, buf, 0, SIZE_MAX).error == Error::OutOfBounds);
  CHECK(rt.buffer_write(t1, buf, 0, Bytes(65)) == Error::OutOfBounds);
  CHECK(rt.buffer_read(t1, buf, 0, 64).value.size() == 64);
  // Another task without a capability is denied; a foreign domain is denied.
  CHECK(rt.buffer_write(t2, buf, 0, data) == Error::PermissionDenied);
  CHECK(rt.buffer_read(t2, buf, 0, 1).error == Error::PermissionDenied);
  CHECK(rt.buffer_read(foreign, buf, 0, 1).error == Error::StaleHandle);
  CHECK(rt.buffer_write(foreign, buf, 0, data) == Error::StaleHandle);
  // A forged task handle is rejected.
  Actor forged{d, {buf.id, buf.gen + 1}};
  CHECK(rt.buffer_read(forged, buf, 0, 1).error == Error::StaleHandle);
  // Shared read-only capability cannot write.
  auto ro = rt.share(t1, buf, t2.task, rights::kRead);
  CHECK(ro);
  CHECK(rt.buffer_write(t2, ro.value, 0, data) == Error::PermissionDenied);
  auto r2 = rt.buffer_read(t2, ro.value, 8, 4);
  CHECK(r2 && r2.value == data);
  // A read-only buffer created directly refuses writes.
  auto robuf = rt.buffer_create(t1, 8, true).value;
  // Escalation is refused: a write right cannot be granted from a read-only capability.
  CHECK(rt.share(t1, robuf, t2.task, rights::kRead | rights::kWrite).error == Error::PermissionDenied);
  CHECK(rt.buffer_write(t1, robuf, 0, data) == Error::PermissionDenied);
  // Sharing the read-only buffer as read-only works.
  auto ro2 = rt.share(t1, robuf, t2.task, rights::kRead);
  CHECK(ro2);
  CHECK(rt.buffer_write(t2, ro2.value, 0, data) == Error::PermissionDenied);
  CHECK(rt.buffer_read(t2, ro2.value, 0, 8).value == Bytes(8, 0));
  // Share with write lets the second task mutate shared memory visible to the first.
  auto rw = rt.share(t1, buf, t2.task, rights::kRead | rights::kWrite | rights::kShare).value;
  Bytes patch = {9, 9};
  CHECK(rt.buffer_write(t2, rw, 0, patch) == Error::Ok);
  auto seen = rt.buffer_read(t1, buf, 0, 2).value;
  CHECK(seen == patch);
  // Releasing the first task's handle invalidates it but not the shared copy.
  CHECK(rt.buffer_release(t1, buf) == Error::Ok);
  CHECK(rt.buffer_read(t1, buf, 0, 1).error == Error::StaleHandle);
  CHECK(rt.buffer_read(t2, rw, 0, 2).value == patch);
  // Limits.
  CHECK(rt.buffer_create(t1, 0).error == Error::InvalidArgument);
  CHECK(rt.buffer_create(t1, (1u << 20) + 1).error == Error::InvalidArgument);
  Runtime tiny(Limits{.domains = 4, .objects_per_domain = 16, .max_buffer_bytes = 8});
  auto td = tiny.create_domain().value;
  auto tt = tiny.create_task(td).value;
  CHECK(tiny.buffer_create(tt, 9).error == Error::InvalidArgument);
  CHECK(tiny.buffer_create(tt, 8).value.id != 0);
}

void test_notifications() {
  Runtime rt;
  auto d = rt.create_domain().value;
  auto t1 = rt.create_task(d).value;
  auto t2 = rt.create_task(d).value;
  auto n = rt.notification_create(t1, "com.apple.sil.status").value;
  CHECK(rt.notification_sequence(t1, n) == 0);
  CHECK(rt.notification_signal(t1, n) == Error::Ok);
  CHECK(rt.notification_sequence(t1, n) == 1);
  // Wait with an observed sequence returns immediately when already advanced.
  uint64_t seen = 0;
  auto w = rt.notification_wait(t1, n, &seen, std::chrono::milliseconds(10));
  CHECK(w && w.value == 1 && seen == 1);
  // Wait with no new signal times out.
  CHECK(rt.notification_wait(t1, n, &seen, std::chrono::milliseconds(20)).error == Error::Timeout);
  // A wait blocks until another thread signals.
  std::thread sig([&] {
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    rt.notification_signal(t1, n);
  });
  auto w2 = rt.notification_wait(t1, n, &seen, std::chrono::milliseconds(2000));
  sig.join();
  CHECK(w2 && w2.value == 2 && seen == 2);
  // Without a capability another task cannot signal or wait.
  CHECK(rt.notification_signal(t2, n) == Error::PermissionDenied);
  CHECK(rt.notification_wait(t2, n, nullptr, std::chrono::milliseconds(1)).error == Error::PermissionDenied);
  // A wait-only capability allows waiting, not signalling.
  auto wait_only = rt.share(t1, n, t2.task, rights::kWait).value;
  CHECK(rt.notification_signal(t2, wait_only) == Error::PermissionDenied);
  CHECK(rt.notification_wait(t2, wait_only, &seen, std::chrono::milliseconds(10)).error == Error::Timeout);
  // Destroying the notification wakes a blocked waiter with Error::Exited.
  Error got = Error::Ok;
  std::thread waiter([&] { got = rt.notification_wait(t1, n, nullptr, std::chrono::seconds(10)).error; });
  std::this_thread::sleep_for(std::chrono::milliseconds(30));
  CHECK(rt.notification_destroy(t1, n) == Error::Ok);
  waiter.join();
  CHECK(got == Error::Exited);
  CHECK(rt.notification_signal(t1, n) == Error::StaleHandle);
  CHECK(rt.notification_wait(t2, wait_only, nullptr, std::chrono::milliseconds(1)).error == Error::Exited);
  // Exit of the owner task destroys its notifications and wakes waiters.
  auto n2 = rt.notification_create(t1, "x").value;
  auto shared = rt.share(t1, n2, t2.task, rights::kWait).value;
  Error got2 = Error::Ok;
  std::thread waiter2([&] { got2 = rt.notification_wait(t2, shared, nullptr, std::chrono::seconds(10)).error; });
  std::this_thread::sleep_for(std::chrono::milliseconds(30));
  CHECK(rt.exit_task(t1) == Error::Ok);
  waiter2.join();
  CHECK(got2 == Error::Exited);
  auto st = rt.stats();
  // The owner's entries are gone; t2's two shared capabilities remain as dead
  // handles that report Exited and hold no waiter.
  CHECK(st.waiters == 0 && st.notifications == 2);
  CHECK(rt.notification_wait(t2, shared, nullptr, std::chrono::milliseconds(1)).error == Error::Exited);
  CHECK(rt.close_handle(t2, shared) == Error::Ok);
  CHECK(rt.close_handle(t2, wait_only) == Error::Ok);
  CHECK(rt.stats().notifications == 0);
}

void test_task_exit_and_domain_cleanup() {
  Runtime rt;
  BackendState bs;
  rt.set_conclave_backend(software_backend, &bs);
  auto d = rt.create_domain().value;
  auto owner = rt.create_task(d).value;
  auto client = rt.create_task(d).value;
  auto conc = rt.conclave_create(owner).value;
  CHECK(rt.conclave_start(owner, conc) == Error::Ok);
  CHECK(rt.service_register(owner, conc, "svc.exit", echo_handler).value.id != 0);
  auto client_ref = rt.service_lookup(client, "svc.exit", rights::kSend).value;
  auto ep = rt.endpoint_open(client, client_ref).value;
  CHECK(rt.buffer_create(owner, 16).value.id != 0);
  CHECK(rt.notification_create(owner, "n").value.id != 0);
  Error got = Error::Ok;
  std::thread caller([&] { got = rt.endpoint_call(client, ep, Bytes{1}, std::chrono::seconds(10)).error; });
  std::this_thread::sleep_for(std::chrono::milliseconds(30));
  // Owner exits: its services, buffers, notifications and conclave vanish and
  // the pending call is failed with Error::Exited. The client's own endpoint
  // handle and service reference stay valid as dead capabilities.
  CHECK(rt.exit_task(owner) == Error::Ok);
  caller.join();
  CHECK(got == Error::Exited);
  auto st = rt.stats(d).value;
  CHECK(st.tasks == 1);
  CHECK(st.conclaves == 0 && st.services == 0 && st.buffers == 0 && st.notifications == 0 &&
        st.pending_calls == 0);
  CHECK(rt.endpoint_call(client, ep, Bytes{1}, std::chrono::milliseconds(10)).error == Error::Exited);
  CHECK(!rt.endpoint_info(client, ep).value.service_active);
  // A new lookup fails: the registry entry died with its owner.
  CHECK(rt.service_lookup(client, "svc.exit").error == Error::NotFound);
  // Domain teardown clears the remaining task.
  CHECK(rt.destroy_domain(d) == Error::Ok);
  auto all = rt.stats();
  CHECK(all.domains == 0 && all.tasks == 0 && all.objects_destroyed >= 3);
  // Handles from the destroyed domain never work again.
  CHECK(rt.conclave_create(owner).error == Error::CrossDomain);
}

void test_isolation_and_lifecycle_matrix() {
  Rig r;
  // Objects of a foreign domain cannot be addressed even with a matching id.
  auto buf = r.rt.buffer_create(r.a, 32).value;
  Handle cross{buf.id, buf.gen};  // domain A handle used with domain B's actor? use actor c
  (void)cross;
  // Task in domain A and domain B use the same integer ids but different generations.
  auto foreign_actor = r.c;
  CHECK(r.rt.buffer_write(foreign_actor, buf, 0, Bytes{1}) == Error::StaleHandle);
  // An endpoint handle cannot be used as a buffer or notification handle.
  auto sreg = r.service("svc.mix");
  auto ep = r.rt.endpoint_open(r.b, r.client(r.b, "svc.mix")).value;
  CHECK(r.rt.buffer_read(r.b, ep, 0, 1).error == Error::StaleHandle);
  CHECK(r.rt.notification_signal(r.b, ep) == Error::StaleHandle);
  CHECK(r.rt.endpoint_info(r.b, sreg).error == Error::StaleHandle);
  // Task b cannot close task a's handle.
  CHECK(r.rt.close_handle(r.b, sreg) == Error::PermissionDenied);
  // Invalid handles everywhere.
  Handle bogus{999999, r.dom.gen};
  CHECK(r.rt.endpoint_info(r.a, bogus).error == Error::StaleHandle);
  // Sharing to a task in another domain is refused.
  CHECK(r.rt.share(r.a, sreg, r.c.task, rights::kSend).error == Error::StaleHandle);
  // Destroying a domain from under another actor invalidates all of its actors.
  auto dm = r.dom2;
  CHECK(r.rt.destroy_domain(dm) == Error::Ok);
  CHECK(r.rt.conclave_create(r.c).error == Error::CrossDomain);
  CHECK(r.rt.buffer_write(r.c, Handle{1, dm.gen}, 0, Bytes{1}) == Error::CrossDomain);
}

}  // namespace

int main(int argc, char** argv) {
  std::setvbuf(stdout, nullptr, _IONBF, 0);
  const char* only = argc > 1 ? argv[1] : nullptr;
  auto run = [&](const char* name, void (*fn)()) {
    if (only && std::strcmp(only, name) != 0) return;
    std::printf("-- %s\n", name);
    fn();
  };
  run("domains", test_domains_and_tasks);
  run("conclave", test_conclave_lifecycle);
  run("registry", test_registry);
  run("endpoint", test_endpoint_request_response);
  run("timeout", test_endpoint_timeout_close_revoke);
  run("concurrent", test_concurrent_calls);
  run("buffers", test_buffers);
  run("notifications", test_notifications);
  run("cleanup", test_task_exit_and_domain_cleanup);
  run("isolation", test_isolation_and_lifecycle_matrix);
  std::printf("exclave_rt host test: %d checks, %d failed\n", g_checks, g_failed);
  return g_failed ? 1 : 0;
}
