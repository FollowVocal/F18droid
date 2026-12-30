// SPDX-License-Identifier: GPL-3.0-or-later
#include "runtime.h"

#include <array>
#include <atomic>
#include <fstream>
#include <future>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <string>
#include <thread>

using namespace exclave;
using namespace std::chrono_literals;

namespace {
void check(bool passed, const char* expression, int line) {
  if (!passed) throw std::runtime_error("line " + std::to_string(line) + ": " + expression);
}
#define CHECK(...) check(static_cast<bool>((__VA_ARGS__)), #__VA_ARGS__, __LINE__)
#define EQ(left, right) CHECK((left) == (right))

template<class T> T value(Result<T> result) {
  if (!result) throw std::runtime_error("unexpected error " +
                                        std::to_string(static_cast<unsigned>(result.error)));
  return std::move(result.value);
}
template<class Function> void test(const char* name, Function body) {
  body();
  std::cout << "PASS " << name << '\n';
}
template<class Predicate> void observe(Predicate ready) {
  auto end = std::chrono::steady_clock::now() + 2s;
  while (!ready() && std::chrono::steady_clock::now() < end) std::this_thread::sleep_for(1ms);
  CHECK(ready());
}
constexpr std::string_view domain = "test.exclaves.domain";
constexpr std::string_view name = "test.exclaves.service";
constexpr std::string_view other_domain = "test.exclaves.other";

struct Session {
  Runtime r;
  Handle context = value(r.create_context());
  Actor actor = value(r.create_task(context));
  Handle conclave = value(r.create_conclave(actor));

  void start() {
    EQ(r.attach(actor, conclave), Error::Ok);
    EQ(r.start(actor, conclave), Error::Ok);
  }
  Handle add(std::string_view service_domain = domain) {
    return value(r.register_service(actor, conclave, service_domain, name));
  }
  Handle lookup() { return value(r.lookup_service(actor, domain, name)); }
  Handle endpoint(Handle ref) {
    auto h = value(r.create_endpoint(actor, ref));
    EQ(r.bind_endpoint(actor, h), Error::Ok);
    EQ(r.activate_endpoint(actor, h), Error::Ok);
    return h;
  }
};
void empty(const Stats& s) {
  CHECK(!s.contexts && !s.tasks && !s.conclaves && !s.services && !s.service_refs &&
        !s.endpoints && !s.buffers && !s.buffer_refs && !s.notifications &&
        !s.subscriptions && !s.pending_queries && !s.waiters);
}
}

int main(int argc, char** argv) {
  try {
    test("01 Runtime Initialization", [] {
      Runtime r({1, 1, 8});
      empty(r.stats());
      auto c = value(r.create_context());
      EQ(r.create_context().error, Error::ResourceExhausted);
      value(r.create_task(c));
      EQ(r.create_task(c).error, Error::ResourceExhausted);
      EQ(r.close_context(c), Error::Ok);
      EQ(r.create_task(c).error, Error::ContextClosed);
      empty(r.stats());
    });
    test("02 Context Isolation", [] {
      Session s; s.start(); s.add();
      auto c = value(s.r.create_context());
      auto outsider = value(s.r.create_task(c));
      EQ(s.r.lookup_service(outsider, domain, name).error, Error::ServiceNotFound);
      EQ(s.r.create_endpoint(outsider, s.lookup()).error, Error::StaleHandle);
      EQ(s.r.attach({s.context, outsider.task}, s.conclave), Error::PermissionDenied);
      Runtime foreign;
      EQ(foreign.create_task(s.context).error, Error::ContextClosed);
      auto peer = value(s.r.create_task(s.context));
      EQ(s.r.detach(peer, s.conclave), Error::PermissionDenied);
      CHECK(s.r.lookup_service(peer, domain, name));
    });
    test("03 Conclave Creation", [] {
      Session s;
      auto other = value(s.r.create_conclave(s.actor));
      CHECK(other != s.conclave);
      auto info = value(s.r.conclave_info(s.actor, s.conclave));
      EQ(info.state, ConclaveState::Created);
      EQ(info.owner, s.actor.task);
      EQ(info.references, 1u);
    });
    test("04 Conclave Binding", [] {
      Session s;
      EQ(s.r.attach(s.actor, s.conclave), Error::Ok);
      EQ(s.r.attach(s.actor, s.conclave), Error::InvalidState);
      EQ(value(s.r.conclave_info(s.actor, s.conclave)).references, 2u);
      EQ(s.r.detach(s.actor, s.conclave), Error::Ok);
      EQ(value(s.r.conclave_info(s.actor, s.conclave)).state, ConclaveState::Unbound);
      EQ(s.r.release_conclave(s.actor, s.conclave), Error::Ok);
      EQ(s.r.attach(s.actor, s.conclave), Error::StaleHandle);
    });
    test("05 Conclave Startup", [] {
      Session s;
      EQ(s.r.start(s.actor, s.conclave), Error::InvalidState);
      EQ(s.r.register_service(s.actor, s.conclave, domain, name).error, Error::ConclaveNotStarted);
      s.start();
      EQ(value(s.r.conclave_info(s.actor, s.conclave)).state, ConclaveState::Started);
      EQ(s.r.start(s.actor, s.conclave), Error::InvalidState);
      EQ(s.r.release_conclave(s.actor, s.conclave), Error::InvalidState);
    });
    test("06 Conclave Failure", [] {
      Session s;
      EQ(s.r.attach(s.actor, s.conclave), Error::Ok);
      EQ(s.r.start(s.actor, s.conclave, true), Error::ResourceExhausted);
      auto info = value(s.r.conclave_info(s.actor, s.conclave));
      EQ(info.state, ConclaveState::Failed);
      EQ(info.last_error, Error::ResourceExhausted);
      EQ(s.r.register_service(s.actor, s.conclave, domain, name).error, Error::ConclaveNotStarted);
      EQ(s.r.detach(s.actor, s.conclave), Error::Ok);
      EQ(s.r.release_conclave(s.actor, s.conclave), Error::Ok);
    });
    test("07 Conclave Cleanup", [] {
      Session s; s.start(); s.add();
      auto ref = s.lookup();
      auto ep = s.endpoint(ref);
      EQ(s.r.stop(s.actor, s.conclave), Error::Ok);
      EQ(s.r.stop(s.actor, s.conclave), Error::InvalidState);
      EQ(s.r.lookup_service(s.actor, domain, name).error, Error::ServiceNotFound);
      EQ(s.r.send_query(s.actor, ep, Operation::Ping).error, Error::ServiceExited);
      EQ(s.r.exit_task(s.actor), Error::Ok);
      auto stats = s.r.stats();
      CHECK(!stats.tasks && !stats.conclaves && !stats.services && !stats.endpoints && !stats.service_refs);
    });
    test("08 Registry Registration rollback", [] {
      Session s; s.start(); s.add();
      EQ(s.r.register_service(s.actor, s.conclave, domain, name).error, Error::Conflict);
      EQ(s.r.register_service(s.actor, s.conclave, domain, "outside.service").error,
         Error::PermissionDenied);
      EQ(s.r.stats().services, 1u);
      s.add(other_domain);
      EQ(s.r.stats().services, 2u);
      Runtime limited({1, 3, 8});
      auto c = value(limited.create_context());
      auto a = value(limited.create_task(c));
      auto h = value(limited.create_conclave(a));
      EQ(limited.attach(a, h), Error::Ok);
      EQ(limited.start(a, h), Error::Ok);
      auto svc = value(limited.register_service(a, h, domain, name));
      EQ(limited.register_service(a, h, other_domain, name).error, Error::ResourceExhausted);
      EQ(limited.stats().services, 1u);
      EQ(limited.unregister_service(a, svc), Error::Ok);
      CHECK(limited.register_service(a, h, other_domain, name));
    });
    test("09 Registry Lookup", [] {
      Session s; s.start(); auto service = s.add();
      auto ref = s.lookup();
      auto info = value(s.r.service_info(s.actor, ref));
      EQ(info.id, service);
      EQ(info.active, true);
      EQ(info.references, 2u);
      EQ(value(s.r.conclave_info(s.actor, s.conclave)).resources, (std::vector<Handle>{service}));
      EQ(s.r.lookup_service(s.actor, other_domain, name).error, Error::ServiceNotFound);
      EQ(s.r.lookup_service(s.actor, domain, "test.exclaves.missing").error, Error::ServiceNotFound);
      EQ(s.r.lookup_service(s.actor, domain, name, static_cast<ServiceType>(99)).error, Error::InvalidArgument);
    });
    test("10 Registry Unregister and active endpoints", [] {
      Session s; s.start(); auto svc = s.add();
      auto ref = s.lookup();
      auto ep = s.endpoint(ref);
      EQ(s.r.unregister_service(value(s.r.create_task(s.context)), svc), Error::PermissionDenied);
      EQ(s.r.unregister_service(s.actor, svc), Error::Ok);
      CHECK(!value(s.r.service_info(s.actor, ref)).active);
      EQ(s.r.create_endpoint(s.actor, ref).error, Error::ServiceExited);
      EQ(value(s.r.endpoint_info(s.actor, ep)).state, EndpointState::Closed);
      EQ(s.r.release_endpoint(s.actor, ep), Error::Ok);
      EQ(s.r.release_service_reference(s.actor, ref), Error::Ok);
      EQ(s.r.release_service_reference(s.actor, ref), Error::StaleHandle);
    });
    test("11 Service ID Collision and no reuse", [] {
      Session s; s.start(); auto first = s.add(); auto ref = s.lookup();
      EQ(s.r.register_service(s.actor, s.conclave, domain, name).error, Error::Conflict);
      auto second = s.add(other_domain);
      CHECK(first.id != second.id && ref.id != first.id);
      EQ(s.r.unregister_service(s.actor, first), Error::Ok);
      auto replacement = s.add();
      CHECK(replacement.id != first.id);
      EQ(s.r.unregister_service(s.actor, first), Error::ServiceNotFound);
      EQ(s.r.create_endpoint(s.actor, ref).error, Error::ServiceExited);
    });
    test("12 Generation Validation", [] {
      Session s; s.start(); s.add();
      auto ref = s.lookup();
      ++ref.generation;
      EQ(s.r.create_endpoint(s.actor, ref).error, Error::StaleHandle);
      Runtime second;
      auto c = value(second.create_context());
      EQ(c.id, s.context.id);
      CHECK(c.generation != s.context.generation);
      EQ(second.create_task(s.context).error, Error::ContextClosed);
    });
    test("13 Endpoint Creation", [] {
      Session s; s.start(); s.add(); auto ref = s.lookup();
      auto first = value(s.r.create_endpoint(s.actor, ref));
      auto second = value(s.r.create_endpoint(s.actor, ref));
      CHECK(first != second);
      EQ(value(s.r.endpoint_info(s.actor, second)).state, EndpointState::Created);
      EQ(s.r.release_endpoint(s.actor, first), Error::InvalidState);
      EQ(s.r.close_endpoint(s.actor, first), Error::Ok);
      EQ(s.r.release_endpoint(s.actor, first), Error::Ok);
      EQ(s.r.release_endpoint(s.actor, first), Error::EndpointInvalid);
    });
    test("14 Endpoint Activation", [] {
      Session s; s.start(); s.add();
      auto ep = value(s.r.create_endpoint(s.actor, s.lookup()));
      EQ(s.r.activate_endpoint(s.actor, ep), Error::InvalidState);
      EQ(s.r.bind_endpoint(s.actor, ep), Error::Ok);
      EQ(s.r.bind_endpoint(s.actor, ep), Error::InvalidState);
      EQ(s.r.activate_endpoint(s.actor, ep), Error::Ok);
      EQ(s.r.activate_endpoint(s.actor, ep), Error::InvalidState);
      EQ(s.r.close_endpoint(s.actor, ep), Error::Ok);
      EQ(s.r.close_endpoint(s.actor, ep), Error::EndpointClosed);
    });
    test("15 Query Reply and peer permission", [] {
      Session s; s.start(); s.add(); auto ep = s.endpoint(s.lookup());
      const Bytes bytes{0, 11, 255};
      auto echo = value(s.r.send_query(s.actor, ep, Operation::Echo, bytes));
      EQ(echo.payload, bytes);
      EQ(echo.status, Error::Ok);
      CHECK(echo.id != echo.response_to && echo.response_to != 0);
      EQ(value(s.r.send_query(s.actor, ep, static_cast<Operation>(800))).status, Error::UnknownOperation);
      EQ(value(s.r.send_query(s.actor, ep, Operation::Ping, bytes)).status, Error::InvalidArgument);
      EQ(s.r.send_query(value(s.r.create_task(s.context)), ep, Operation::Ping).error,
         Error::PermissionDenied);
    });
    test("16 Invalid wire message and length overflow", [] {
      Session s; s.start(); s.add(); auto ep = s.endpoint(s.lookup());
      auto bytes = value(encode_message({17, 0, 3, Error::Ok, {1, 3}}));
      auto reply = value(decode_message(value(s.r.send_wire(s.actor, ep, bytes))));
      EQ(reply.response_to, 17u);
      auto invalid = bytes;
      invalid[4] = 9;
      EQ(s.r.send_wire(s.actor, ep, invalid).error, Error::ProtocolMismatch);
      invalid = bytes;
      invalid.pop_back();
      EQ(s.r.send_wire(s.actor, ep, invalid).error, Error::InvalidArgument);
      invalid = bytes;
      invalid[11] = 255;
      EQ(s.r.send_wire(s.actor, ep, invalid).error, Error::MessageTooLarge);
      EQ(s.r.send_query(s.actor, ep, Operation::Echo, Bytes(kMaxPayload + 1)).error, Error::MessageTooLarge);
      EQ(value(s.r.send_query(s.actor, ep, Operation::Echo, Bytes(kMaxPayload, 85))).payload.size(), kMaxPayload);
      EQ(s.r.send_wire(s.actor, ep, {}).error, Error::InvalidArgument);
    });
    test("17 Timeout and service exit while pending", [] {
      Session s; s.start(); auto service = s.add(); auto ep = s.endpoint(s.lookup());
      EQ(s.r.send_query(s.actor, ep, Operation::Ping, {}, {8ms, 100ms}).error, Error::Timeout);
      EQ(s.r.stats().pending_queries, 0u);
      auto pending = std::async(std::launch::async, [&] {
        return s.r.send_query(s.actor, ep, Operation::Ping, {}, {3s, 2500ms});
      });
      observe([&] { return s.r.stats().pending_queries == 1; });
      EQ(s.r.unregister_service(s.actor, service), Error::Ok);
      EQ(pending.get().error, Error::ServiceExited);
    });
    test("18 Buffer Copyin", [] {
      Session s; auto h = value(s.r.create_buffer(s.actor, BufferType::Bytes, 8));
      Bytes bytes{3, 4, 5};
      EQ(s.r.copyin(s.actor, h, 2, bytes), Error::Ok);
      EQ(s.r.copyin(s.actor, h, std::numeric_limits<size_t>::max(), bytes), Error::OutOfBounds);
      EQ(s.r.copyin(s.actor, h, 6, bytes), Error::OutOfBounds);
      EQ(value(s.r.copyout(s.actor, h, 0, 8)), (Bytes{0, 0, 3, 4, 5, 0, 0, 0}));
      auto ro = value(s.r.create_buffer(s.actor, BufferType::Bytes, 8, true));
      EQ(s.r.copyin(s.actor, ro, 0, bytes), Error::ReadOnly);
    });
    test("19 Buffer Copyout and type", [] {
      Session s; auto h = value(s.r.create_buffer(s.actor, BufferType::Words, 8));
      Bytes word{8, 6, 7, 5};
      EQ(s.r.copyin(s.actor, h, 4, word), Error::Ok);
      EQ(value(s.r.copyout(s.actor, h, 4, 4)), word);
      EQ(s.r.copyout(s.actor, h, 4, std::numeric_limits<size_t>::max()).error, Error::OutOfBounds);
      EQ(s.r.copyout(s.actor, h, 1, 4).error, Error::InvalidArgument);
      EQ(s.r.retain_buffer(s.actor, h, BufferType::Bytes).error, Error::InvalidArgument);
    });
    test("20 Reference Count", [] {
      Session s; auto h = value(s.r.create_buffer(s.actor, BufferType::Bytes, 8));
      auto other = value(s.r.retain_buffer(s.actor, h, BufferType::Bytes));
      EQ(s.r.stats().buffers, 1u);
      EQ(value(s.r.buffer_references(s.actor, other)), 2u);
      EQ(s.r.release_buffer(s.actor, h), Error::Ok);
      EQ(s.r.release_buffer(s.actor, h), Error::StaleHandle);
      EQ(value(s.r.buffer_references(s.actor, other)), 1u);
      EQ(s.r.release_buffer(s.actor, other), Error::Ok);
      EQ(s.r.stats().buffers, 0u);
    });
    test("21 Notification Signal and multiple listeners", [] {
      Session s;
      auto n = value(s.r.create_notification(s.actor));
      auto a = value(s.r.register_notification(s.actor, n));
      auto b = value(s.r.register_notification(s.actor, n));
      EQ(s.r.signal(value(s.r.create_task(s.context)), n), Error::PermissionDenied);
      EQ(s.r.signal(s.actor, n), Error::Ok);
      EQ(value(s.r.wait(s.actor, a, 0ms)), 1u);
      EQ(value(s.r.wait(s.actor, b, 0ms)), 1u);
      EQ(s.r.wait(s.actor, a, 0ms).error, Error::Timeout);
      EQ(s.r.unregister_notification(s.actor, b), Error::Ok);
      EQ(s.r.destroy_notification(s.actor, n), Error::Ok);
      EQ(s.r.wait(s.actor, a, 0ms).error, Error::StaleHandle);
    });
    test("22 Notification Wait, cancellation and destruction", [] {
      Session s;
      auto n = value(s.r.create_notification(s.actor));
      auto h = value(s.r.register_notification(s.actor, n));
      auto waiting = [&] { return std::async(std::launch::async, [&] { return s.r.wait(s.actor, h, 3s); }); };
      auto result = waiting();
      observe([&] { return s.r.stats().waiters == 1; });
      EQ(s.r.wait(s.actor, h, 1ms).error, Error::Conflict);
      EQ(s.r.cancel_wait(s.actor, h), Error::Ok);
      EQ(result.get().error, Error::Cancelled);
      result = waiting();
      observe([&] { return s.r.stats().waiters == 1; });
      EQ(s.r.signal(s.actor, n), Error::Ok);
      EQ(value(result.get()), 1u);
      result = waiting();
      observe([&] { return s.r.stats().waiters == 1; });
      EQ(s.r.destroy_notification(s.actor, n), Error::Ok);
      EQ(result.get().error, Error::StaleHandle);
    });
    test("23 Concurrent queries and concurrent close", [] {
      Session s; s.start(); s.add(); auto ep = s.endpoint(s.lookup());
      std::atomic<int> replies{};
      {
        std::vector<std::jthread> threads;
        for (unsigned i = 0; i < 8; ++i) threads.emplace_back([&] {
          for (int j = 0; j < 64; ++j) {
            auto reply = s.r.send_query(s.actor, ep, Operation::Echo, {uint8_t(j)});
            if (reply && reply.value.status == Error::Ok && reply.value.payload == Bytes{uint8_t(j)}) ++replies;
          }
        });
      }
      EQ(replies.load(), 512);
      auto result = std::async(std::launch::async, [&] {
        return s.r.send_query(s.actor, ep, Operation::Ping, {}, {3s, 2500ms});
      });
      observe([&] { return s.r.stats().pending_queries == 1; });
      std::array<Error, 2> closed;
      std::jthread one([&] { closed[0] = s.r.close_endpoint(s.actor, ep); });
      std::jthread two([&] { closed[1] = s.r.close_endpoint(s.actor, ep); });
      one.join(); two.join();
      CHECK((closed[0] == Error::Ok && closed[1] == Error::EndpointClosed) ||
            (closed[1] == Error::Ok && closed[0] == Error::EndpointClosed));
      EQ(result.get().error, Error::EndpointClosed);
      EQ(value(s.r.endpoint_info(s.actor, ep)).state, EndpointState::Closed);
    });
    test("24 Resource Cleanup with active waiter and query", [] {
      Session s; s.start(); s.add(); auto ep = s.endpoint(s.lookup());
      auto b = value(s.r.create_buffer(s.actor, BufferType::Bytes, 24));
      value(s.r.retain_buffer(s.actor, b, BufferType::Bytes));
      auto n = value(s.r.create_notification(s.actor));
      auto sub = value(s.r.register_notification(s.actor, n));
      auto waiter = std::async(std::launch::async, [&] { return s.r.wait(s.actor, sub, 3s); });
      auto query = std::async(std::launch::async, [&] {
        return s.r.send_query(s.actor, ep, Operation::Echo, {}, {3s, 2500ms});
      });
      observe([&] { auto st = s.r.stats(); return st.waiters == 1 && st.pending_queries == 1; });
      EQ(s.r.close_context(s.context), Error::Ok);
      EQ(waiter.get().error, Error::ContextClosed);
      EQ(query.get().error, Error::ContextClosed);
      empty(s.r.stats());
    });
    test("25 Full End-to-End Runtime", [] {
      Runtime r;
      auto c = value(r.create_context());
      auto a = value(r.create_task(c));
      auto h = value(r.create_conclave(a));
      EQ(value(r.conclave_info(a, h)).state, ConclaveState::Created);
      std::cout << "TRACE initialized context=" << c.id << " conclave=" << h.id << " created\n";
      EQ(r.attach(a, h), Error::Ok);
      EQ(value(r.conclave_info(a, h)).state, ConclaveState::Bound);
      EQ(r.start(a, h), Error::Ok);
      EQ(value(r.conclave_info(a, h)).state, ConclaveState::Started);
      auto service = value(r.register_service(a, h, domain, name));
      auto ref = value(r.lookup_service(a, domain, name));
      EQ(value(r.service_info(a, ref)).id, service);
      auto ep = value(r.create_endpoint(a, ref));
      EQ(r.bind_endpoint(a, ep), Error::Ok);
      EQ(r.activate_endpoint(a, ep), Error::Ok);
      EQ(value(r.endpoint_info(a, ep)).state, EndpointState::Active);
      std::cout << "TRACE bound/started registered/lookup service=" << service.id << " endpoint=" << ep.id << " active\n";
      auto pong = value(r.send_query(a, ep, Operation::Ping));
      EQ(pong.payload, (Bytes{'P', 'O', 'N', 'G'}));
      CHECK(pong.response_to != 0);
      auto state = value(r.send_query(a, ep, Operation::GetRuntimeState));
      std::string snapshot(state.payload.begin(), state.payload.end());
      EQ(snapshot, "conclave=started;services=1;endpoints=1;conclaves=1");
      auto echo = value(r.send_query(a, ep, Operation::Echo, {0, 11, 255}));
      EQ(echo.payload, (Bytes{0, 11, 255}));
      std::cout << "TRACE PING=PONG response_to=" << pong.response_to
                << " GET_RUNTIME_STATE " << snapshot << " ECHO=0,11,255\n";
      EQ(r.close_endpoint(a, ep), Error::Ok);
      EQ(r.release_endpoint(a, ep), Error::Ok);
      EQ(r.release_service_reference(a, ref), Error::Ok);
      EQ(r.unregister_service(a, service), Error::Ok);
      EQ(r.stop(a, h), Error::Ok);
      EQ(value(r.conclave_info(a, h)).state, ConclaveState::Stopped);
      EQ(r.detach(a, h), Error::Ok);
      EQ(r.release_conclave(a, h), Error::Ok);
      EQ(r.close_context(c), Error::Ok);
      empty(r.stats());
      std::cout << "TRACE release/unregister/stop/destroy all resources zero\n";
    });
    test("26 SYNTHETIC REPLAY FIX-04.1", [&] {
      CHECK(matches_historical_failure({46, 3, 0xe00002bc, 5}));
      CHECK(!matches_historical_failure({0, 3, 0xe00002bc, 5}));
      if (argc == 2) {
        std::ifstream source(argv[1]);
        CHECK(source);
        bool trap = false, tb = false, sil = false, signal = false;
        for (std::string line; std::getline(source, line);) {
          trap |= line.find("_exclaves_ctl_trap(0, 0x6000000, 0, 0) = 0x2e") != std::string::npos;
          if (!trap) continue;
          tb |= line.find("Error creating SILServerEndpoint (tbErr:3)") != std::string::npos;
          sil |= line.find("Failed to create SIL Server Client ! err: e00002bc") != std::string::npos;
          signal |= line.find("backboardd") != std::string::npos &&
                    line.find("signal 5") != std::string::npos;
        }
        CHECK(trap && tb && sil && signal);
        std::cout << "TRACE historical source matched; replay is synthetic\n";
      }
    });
  } catch (const std::exception& err) {
    std::cerr << "FAIL " << err.what() << '\n';
    return 1;
  }
}
