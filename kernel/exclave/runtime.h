// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "types.h"

#include <memory>
#include <span>
#include <string_view>

namespace exclave {

// Host-only test fixture. The caller must keep Runtime alive until all invocations finish.
class Runtime {
 public:
  explicit Runtime(Limits limits = {});
  ~Runtime();
  Runtime(const Runtime&) = delete;
  Runtime& operator=(const Runtime&) = delete;

  Result<Handle> create_context();
  Error close_context(Handle context);
  Result<Actor> create_task(Handle context);
  Error exit_task(Actor actor);
  Stats stats();
  Result<Stats> stats(Handle context);

  Result<Handle> create_conclave(Actor actor);
  Error attach(Actor actor, Handle conclave);
  Error detach(Actor actor, Handle conclave);
  Error start(Actor actor, Handle conclave, bool fail_fixture_start = false);
  Error stop(Actor actor, Handle conclave);
  Error release_conclave(Actor actor, Handle conclave);
  Result<ConclaveInfo> conclave_info(Actor actor, Handle conclave);

  Result<Handle> register_service(Actor actor, Handle conclave, std::string_view domain,
                                  std::string_view name, ServiceType type = ServiceType::Fixture);
  Result<Handle> lookup_service(Actor actor, std::string_view domain, std::string_view name,
                                ServiceType type = ServiceType::Fixture);
  Result<ServiceInfo> service_info(Actor actor, Handle reference);
  Error release_service_reference(Actor actor, Handle reference);
  Error unregister_service(Actor actor, Handle service);

  Result<Handle> create_endpoint(Actor actor, Handle service_reference);
  Error bind_endpoint(Actor actor, Handle endpoint);
  Error activate_endpoint(Actor actor, Handle endpoint);
  Error close_endpoint(Actor actor, Handle endpoint);
  Error release_endpoint(Actor actor, Handle endpoint);
  Result<EndpointInfo> endpoint_info(Actor actor, Handle endpoint);
  Result<Message> send_query(Actor actor, Handle endpoint, Operation operation,
                             Bytes payload = {}, QueryOptions options = {});
  Result<Bytes> send_wire(Actor actor, Handle endpoint, const Bytes& request,
                          QueryOptions options = {});

  Result<Handle> create_buffer(Actor actor, BufferType type, size_t size, bool read_only = false);
  Result<Handle> retain_buffer(Actor actor, Handle buffer, BufferType expected);
  Result<size_t> buffer_references(Actor actor, Handle buffer);
  Error copyin(Actor actor, Handle buffer, size_t offset, std::span<const uint8_t> data);
  Result<Bytes> copyout(Actor actor, Handle buffer, size_t offset, size_t size);
  Error release_buffer(Actor actor, Handle buffer);

  Result<Handle> create_notification(Actor actor);
  Result<Handle> register_notification(Actor actor, Handle notification);
  Error signal(Actor actor, Handle notification);
  Result<uint64_t> wait(Actor actor, Handle subscription, std::chrono::milliseconds timeout);
  Error cancel_wait(Actor actor, Handle subscription);
  Error unregister_notification(Actor actor, Handle subscription);
  Error destroy_notification(Actor actor, Handle notification);

 private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

} // namespace exclave
