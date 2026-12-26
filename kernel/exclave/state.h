// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "runtime.h"

#include <condition_variable>
#include <map>
#include <mutex>
#include <set>
#include <string>

namespace exclave {

struct Runtime::Impl {
  struct Conclave {
    Handle owner;
    ConclaveState state{ConclaveState::Created};
    Error failure{Error::Ok};
  };
  struct Service {
    Handle owner, id, conclave;
    std::string domain, name;
    ServiceType type;
    bool active{true};
  };
  struct Endpoint {
    Handle owner;
    std::shared_ptr<Service> service;
    EndpointState state{EndpointState::Created};
    size_t pending{};
  };
  struct Buffer {
    BufferType type;
    bool read_only;
    Bytes bytes;
  };
  struct Notification {
    Handle owner;
    uint64_t sequence{};
    bool alive{true};
  };
  struct Subscription {
    Handle owner;
    std::shared_ptr<Notification> notification;
    uint64_t observed{};
    bool waiting{}, cancelled{}, registered{true};
  };
  template<class T> struct Ref {
    Handle owner;
    std::shared_ptr<T> object;
  };
  struct Context {
    std::set<uint64_t> tasks;
    std::map<uint64_t, Conclave> conclaves;
    std::map<uint64_t, std::shared_ptr<Service>> services;
    std::map<uint64_t, Ref<Service>> references;
    std::map<uint64_t, std::shared_ptr<Endpoint>> endpoints;
    std::map<uint64_t, Ref<Buffer>> buffers;
    std::map<uint64_t, std::shared_ptr<Notification>> notifications;
    std::map<uint64_t, std::shared_ptr<Subscription>> subscriptions;
    size_t pending{}, waiters{};
  };
  Limits limits;
  uint64_t generation;
  uint64_t next{1};
  std::mutex mutex;
  std::condition_variable changed;
  std::map<uint64_t, std::shared_ptr<Context>> contexts;

  explicit Impl(Limits config);
  Handle allocate(Context* context = nullptr);
  bool valid(Handle id) const { return id && id.generation == generation; }
  std::shared_ptr<Context> get_context(Handle context);
  Result<std::shared_ptr<Context>> access(Actor actor);
  Result<Conclave*> owned_conclave(Context& c, Actor actor, Handle handle);
  Result<std::shared_ptr<Endpoint>> endpoint(Context& c, Actor actor, Handle handle);
  Result<std::shared_ptr<Subscription>> subscription(Context& c, Actor actor, Handle handle);

  static Stats collect(const Context& c);
  static void revoke(Context& c, Service& svc);
  static void shutdown_notification(Context& c, Notification& note);
  void discard_task(Context& c, Handle task);
};

} // namespace exclave
