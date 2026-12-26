// SPDX-License-Identifier: GPL-3.0-or-later
#include "state.h"

#include <atomic>
#include <limits>

namespace exclave {
namespace {
uint64_t issue_generation() {
  static std::atomic<uint64_t> next{1};
  auto value = next.load(std::memory_order_relaxed);
  while (value != std::numeric_limits<uint64_t>::max()) {
    if (next.compare_exchange_weak(value, value + 1, std::memory_order_relaxed)) return value;
  }
  return 0;
}
}

Runtime::Impl::Impl(Limits config) : limits(config), generation(issue_generation()) {}
Runtime::Runtime(Limits limits) : impl_(std::make_unique<Impl>(limits)) {}
Runtime::~Runtime() = default;

Handle Runtime::Impl::allocate(Context* c) {
  if (c && c->tasks.size() + c->conclaves.size() + c->services.size() +
           c->references.size() + c->endpoints.size() + c->buffers.size() +
           c->notifications.size() + c->subscriptions.size() >= limits.objects_per_context) {
    return {};
  }
  if (!generation || next == std::numeric_limits<uint64_t>::max()) return {};
  return {next++, generation};
}

std::shared_ptr<Runtime::Impl::Context> Runtime::Impl::get_context(Handle h) {
  if (!valid(h)) return {};
  auto it = contexts.find(h.id);
  return it == contexts.end() ? nullptr : it->second;
}
Result<std::shared_ptr<Runtime::Impl::Context>> Runtime::Impl::access(Actor actor) {
  auto c = get_context(actor.context);
  if (!c) return {Error::ContextClosed};
  if (!valid(actor.task) || !c->tasks.contains(actor.task.id)) return {Error::PermissionDenied};
  return {Error::Ok, std::move(c)};
}

Result<Handle> Runtime::create_context() {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  if (r.contexts.size() >= r.limits.contexts) return {Error::ResourceExhausted};
  auto id = r.allocate();
  if (!id) return {Error::ResourceExhausted};
  r.contexts.emplace(id.id, std::make_shared<Impl::Context>());
  return {Error::Ok, id};
}
Result<Actor> Runtime::create_task(Handle context) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.get_context(context);
  if (!c) return {Error::ContextClosed};
  auto id = r.allocate(c.get());
  if (!id) return {Error::ResourceExhausted};
  c->tasks.insert(id.id);
  return {Error::Ok, {context, id}};
}
Error Runtime::close_context(Handle context) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.get_context(context);
  if (!c) return Error::ContextClosed;
  while (!c->tasks.empty()) r.discard_task(*c, {*c->tasks.begin(), r.generation});
  r.contexts.erase(context.id);
  r.changed.notify_all();
  return Error::Ok;
}
Error Runtime::exit_task(Actor actor) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  r.discard_task(*c.value, actor.task);
  r.changed.notify_all();
  return Error::Ok;
}
void Runtime::Impl::discard_task(Context& c, Handle task) {
  for (auto it = c.services.begin(); it != c.services.end();) {
    if (it->second->owner == task) {
      revoke(c, *it->second);
      it = c.services.erase(it);
    } else ++it;
  }
  for (auto it = c.notifications.begin(); it != c.notifications.end();) {
    if (it->second->owner == task) {
      shutdown_notification(c, *it->second);
      it = c.notifications.erase(it);
    } else ++it;
  }
  std::erase_if(c.endpoints, [task](const auto& item) {
    if (item.second->owner != task) return false;
    item.second->state = EndpointState::Closed;
    return true;
  });
  std::erase_if(c.subscriptions, [task](const auto& item) {
    if (item.second->owner != task) return false;
    item.second->registered = false;
    return true;
  });
  std::erase_if(c.references, [task](const auto& item) { return item.second.owner == task; });
  std::erase_if(c.buffers, [task](const auto& item) { return item.second.owner == task; });
  std::erase_if(c.conclaves, [task](const auto& item) { return item.second.owner == task; });
  c.tasks.erase(task.id);
}

Stats Runtime::Impl::collect(const Context& c) {
  std::set<const Buffer*> buffers;
  for (const auto& [id, ref] : c.buffers) buffers.insert(ref.object.get());
  return {1, c.tasks.size(), c.conclaves.size(), c.services.size(), c.references.size(),
          c.endpoints.size(), buffers.size(), c.buffers.size(), c.notifications.size(),
          c.subscriptions.size(), c.pending, c.waiters};
}
Stats Runtime::stats() {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  Stats sum;
  for (const auto& [id, c] : r.contexts) {
    const auto s = Impl::collect(*c);
    sum.contexts += s.contexts;
    sum.tasks += s.tasks;
    sum.conclaves += s.conclaves;
    sum.services += s.services;
    sum.service_refs += s.service_refs;
    sum.endpoints += s.endpoints;
    sum.buffers += s.buffers;
    sum.buffer_refs += s.buffer_refs;
    sum.notifications += s.notifications;
    sum.subscriptions += s.subscriptions;
    sum.pending_queries += s.pending_queries;
    sum.waiters += s.waiters;
  }
  return sum;
}
Result<Stats> Runtime::stats(Handle context) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.get_context(context);
  if (!c) return {Error::ContextClosed};
  return {Error::Ok, Impl::collect(*c)};
}
} // namespace exclave
