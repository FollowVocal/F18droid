// SPDX-License-Identifier: GPL-3.0-or-later
// Internal state shared by the runtime's translation units. Not installed.
#pragma once

#include "runtime.h"

#include <condition_variable>
#include <deque>
#include <map>
#include <mutex>
#include <set>

namespace idroid::exclave_rt {

struct Endpoint;
struct Service;

struct Pending {
  std::weak_ptr<Service> service;
  std::weak_ptr<Endpoint> endpoint;
  Bytes request;
  Bytes reply;
  Error status{Error::Ok};     // handler status (valid when done && transport == Ok)
  Error transport{Error::Ok};  // Ok, Timeout, Closed, Exited
  bool done{false};
  bool abandoned{false};
  bool accounted{false};       // pending counters already decremented
};

struct Service {
  Handle id;
  Handle owner;       // task handle
  Handle conclave;
  uint64_t resource_id{};  // SERVICE resource id (0..191), stable for this registration
  std::string name;
  Handler handler{};
  void* handler_ctx{};
  bool active{true};
  bool static_service{};   // registered from the static resource table at conclave start
  std::deque<std::shared_ptr<Pending>> queue;
  size_t pending{};
  size_t references{};
};

struct Endpoint {
  Handle owner;  // task handle
  std::shared_ptr<Service> service;
  uint32_t cap_rights{};
  EndpointState state{EndpointState::Open};
  size_t pending{};
};

struct Buffer {
  size_t size{};
  bool read_only{};
  Bytes data;
  uint64_t writes{};
};

struct Notification {
  Handle owner;
  std::string name;
  uint64_t sequence{};
  bool alive{true};
  size_t waiters{};
};

struct Ref {
  Handle owner;
  uint32_t cap_rights{};
};

struct ServiceRef {
  Handle owner;
  uint32_t cap_rights{};
  std::shared_ptr<Service> service;
};

struct BufferRef {
  Handle owner;
  uint32_t cap_rights{};
  std::shared_ptr<Buffer> buffer;
};

struct NotificationRef {
  Handle owner;
  uint32_t cap_rights{};
  std::shared_ptr<Notification> notification;
};

struct Conclave {
  Handle owner;
  ConclaveState state{ConclaveState::Created};
  Error last_error{Error::Ok};
  std::set<uint64_t> services;  // dynamic handles of services registered by this conclave
  // Static resource name when the conclave was created from the static table
  // (empty for dynamically created conclaves).
  std::string static_name;
  // Static service name -> SERVICE resource id. Assigned on first start and
  // reused on later restarts of the same conclave object (stable id).
  std::map<std::string, uint32_t> static_service_slots;
};

struct Domain {
  uint64_t gen{};
  uint64_t next_id{1};
  // Monotonic allocator for SERVICE resource ids. The native interface
  // (endpoint_call) bounds the id by CONCLAVE_SERVICE_MAX=192; ids are never
  // reused inside one domain generation, so a revoked service's id can never
  // alias a later registration.
  uint32_t next_service_resource_id{1};
  std::set<uint64_t> tasks;
  std::map<uint64_t, Conclave> conclaves;
  std::map<uint64_t, std::shared_ptr<Service>> services;
  std::map<uint32_t, std::shared_ptr<Service>> service_slots;  // resource id -> service
  std::map<uint64_t, ServiceRef> service_refs;
  std::map<uint64_t, std::shared_ptr<Endpoint>> endpoints;
  std::map<uint64_t, BufferRef> buffers;
  std::map<uint64_t, NotificationRef> notifications;
};

struct StaticServiceDecl {
  std::string name;
  Handler handler{};
  void* ctx{};
};

struct StaticConclaveDecl {
  uint64_t resource_id{};
  std::string name;
  std::vector<StaticServiceDecl> services;
};

struct Runtime::Impl {
  explicit Impl(Limits config);
  Limits limits;
  Backend backend{};
  void* backend_ctx{};
  mutable std::mutex mu;
  std::condition_variable cv;
  std::map<uint64_t, std::shared_ptr<Domain>> domains;  // keyed by domain handle id
  mutable Stats counters{};                             // cumulative counters

  // Static resource table (xnuproxy model). Empty in production.
  std::map<std::string, StaticConclaveDecl> static_conclaves;
  uint64_t next_static_resource_id{1};

  uint64_t next_domain{1};
  Handle next_id(Domain& d);
  std::shared_ptr<Domain> domain(Handle h) const;
  Result<std::shared_ptr<Domain>> access(Actor a) const;
  bool owns_task(const Domain& d, Handle task) const { return d.tasks.contains(task.id); }

  // Typed lookup helpers. They return nullptr when the handle is not a live
  // object of that type in d (including a foreign domain generation).
  std::shared_ptr<Service> service(const Domain& d, Handle h) const;
  // Resolves either the registration handle (owned by the registering task,
  // all service rights) or a lookup reference (owned by the looking-up task,
  // rights from the reference). Returns PermissionDenied when the caller does
  // not hold `need`.
  Result<std::shared_ptr<Service>> resolve_service(Domain& d, Handle h, Handle task, uint32_t need) const;
  ServiceRef* service_ref(Domain& d, Handle h) const;
  std::shared_ptr<Endpoint> endpoint(const Domain& d, Handle h) const;
  BufferRef* buffer_ref(Domain& d, Handle h) const;
  NotificationRef* notification_ref(Domain& d, Handle h) const;

  // Allocates a SERVICE resource id in [1, kServiceResourceIdMax-1]; 0 when
  // the domain has exhausted its resource id space.
  uint32_t alloc_service_resource_id(Domain& d);
  // Registers the static services declared for c.static_name. Called with mu
  // held when the conclave transitions to Running.
  Error register_static_services_locked(Domain& d, const Handle& conclave_handle, Conclave& c);

  // Effects that must run with mu held.
  void complete_locked(const std::shared_ptr<Pending>& p);
  void revoke_service(Domain& d, Service& svc);
  void destroy_notification(Notification& n);
  void discard_task(Domain& d, uint64_t task_id);
  static void count_domain(const Domain& d, Stats& s);
};

}  // namespace idroid::exclave_rt