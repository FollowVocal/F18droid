// SPDX-License-Identifier: GPL-3.0-or-later
#include "internal.h"

#include <algorithm>

namespace idroid::exclave_rt {

const char* error_name(Error e) {
  switch (e) {
    case Error::Ok: return "ok";
    case Error::InvalidArgument: return "invalid_argument";
    case Error::PermissionDenied: return "permission_denied";
    case Error::NotFound: return "not_found";
    case Error::InvalidState: return "invalid_state";
    case Error::Exhausted: return "exhausted";
    case Error::StaleHandle: return "stale_handle";
    case Error::Timeout: return "timeout";
    case Error::Closed: return "closed";
    case Error::Exited: return "exited";
    case Error::OutOfBounds: return "out_of_bounds";
    case Error::ReadOnly: return "read_only";
    case Error::Unsupported: return "unsupported";
    case Error::Conflict: return "conflict";
    case Error::CrossDomain: return "cross_domain";
    case Error::Cancelled: return "cancelled";
  }
  return "unknown";
}

Runtime::Impl::Impl(Limits config) : limits(config) {
  if (!limits.domains) limits.domains = 1;
  if (!limits.objects_per_domain) limits.objects_per_domain = 1;
  if (!limits.max_call_payload) limits.max_call_payload = 1;
  if (!limits.max_reply_payload) limits.max_reply_payload = 1;
  if (!limits.max_pending_per_service) limits.max_pending_per_service = 1;
}

Handle Runtime::Impl::next_id(Domain& d) {
  // Object ids are monotonic inside a domain and never reused; the domain
  // generation ties a handle to its isolation domain.
  if (d.next_id == 0 || d.tasks.size() + d.conclaves.size() + d.services.size() +
                              d.service_refs.size() + d.endpoints.size() +
                              d.buffers.size() + d.notifications.size() >=
          limits.objects_per_domain) {
    return {};
  }
  return {d.next_id++, d.gen};
}

uint32_t Runtime::Impl::alloc_service_resource_id(Domain& d) {
  // SERVICE resource ids are bounded by the native endpoint_call interface
  // (CONCLAVE_SERVICE_MAX = 192). 0 is never issued so an unset id cannot be
  // mistaken for a valid one. Ids are monotonic per domain generation: a
  // revoked service id is never handed to a later registration.
  if (d.next_service_resource_id == 0 || d.next_service_resource_id >= kServiceResourceIdMax) return 0;
  return d.next_service_resource_id++;
}

Error Runtime::Impl::register_static_services_locked(Domain& d, const Handle& conclave_handle,
                                                      Conclave& c) {
  auto it = static_conclaves.find(c.static_name);
  if (c.static_name.empty() || it == static_conclaves.end()) return Error::Ok;
  for (const auto& decl : it->second.services) {
    uint32_t rid = 0;
    if (auto slot = c.static_service_slots.find(decl.name); slot != c.static_service_slots.end()) {
      rid = slot->second;  // restart of the same conclave object: keep the stable id
    } else {
      rid = alloc_service_resource_id(d);
      if (!rid) return Error::Exhausted;
      c.static_service_slots.emplace(decl.name, rid);
    }
    auto id = next_id(d);
    if (!id) return Error::Exhausted;
    auto svc = std::make_shared<Service>();
    svc->id = id;
    svc->owner = c.owner;
    svc->conclave = conclave_handle;
    svc->resource_id = rid;
    svc->name = decl.name;
    svc->handler = decl.handler;
    svc->handler_ctx = decl.ctx;
    svc->static_service = true;
    d.services.emplace(id.id, svc);
    d.service_slots.emplace(rid, svc);
    c.services.insert(id.id);
  }
  return Error::Ok;
}

std::shared_ptr<Domain> Runtime::Impl::domain(Handle h) const {
  if (!h) return nullptr;
  auto it = domains.find(h.id);
  if (it == domains.end() || it->second->gen != h.gen) return nullptr;
  return it->second;
}

Result<std::shared_ptr<Domain>> Runtime::Impl::access(Actor a) const {
  auto d = domain(a.domain);
  if (!d) return {Error::CrossDomain};
  if (!a.task || a.task.gen != d->gen || !d->tasks.contains(a.task.id))
    return {Error::StaleHandle};
  return {Error::Ok, std::move(d)};
}

std::shared_ptr<Service> Runtime::Impl::service(const Domain& d, Handle h) const {
  if (!h || h.gen != d.gen) return nullptr;
  auto it = d.services.find(h.id);
  return it == d.services.end() ? nullptr : it->second;
}
ServiceRef* Runtime::Impl::service_ref(Domain& d, Handle h) const {
  if (!h || h.gen != d.gen) return nullptr;
  auto it = d.service_refs.find(h.id);
  return it == d.service_refs.end() ? nullptr : &it->second;
}
std::shared_ptr<Endpoint> Runtime::Impl::endpoint(const Domain& d, Handle h) const {
  if (!h || h.gen != d.gen) return nullptr;
  auto it = d.endpoints.find(h.id);
  return it == d.endpoints.end() ? nullptr : it->second;
}
BufferRef* Runtime::Impl::buffer_ref(Domain& d, Handle h) const {
  if (!h || h.gen != d.gen) return nullptr;
  auto it = d.buffers.find(h.id);
  return it == d.buffers.end() ? nullptr : &it->second;
}
NotificationRef* Runtime::Impl::notification_ref(Domain& d, Handle h) const {
  if (!h || h.gen != d.gen) return nullptr;
  auto it = d.notifications.find(h.id);
  return it == d.notifications.end() ? nullptr : &it->second;
}

void Runtime::Impl::complete_locked(const std::shared_ptr<Pending>& p) {
  if (p->accounted) return;
  p->accounted = true;
  if (auto s = p->service.lock()) {
    if (s->pending) s->pending--;
  }
  if (auto e = p->endpoint.lock()) {
    if (e->pending) e->pending--;
  }
}

void Runtime::Impl::revoke_service(Domain& d, Service& svc) {
  if (svc.active) {
    svc.active = false;
    counters.revocations++;
  }
  // Wake every request still queued or in flight; queued ones are abandoned so
  // the server loop never delivers them.
  for (auto& p : svc.queue) {
    p->transport = Error::Exited;
    p->done = true;
    p->abandoned = true;
    complete_locked(p);
  }
  svc.queue.clear();
  for (auto& [id, ep] : d.endpoints) {
    if (ep->service.get() == &svc) ep->state = EndpointState::Closed;
  }
  cv.notify_all();
}

void Runtime::Impl::destroy_notification(Notification& n) {
  if (n.alive) {
    n.alive = false;
    counters.objects_destroyed++;
  }
  cv.notify_all();
}

void Runtime::Impl::count_domain(const Domain& d, Stats& s) {
  s.domains += 1;
  s.tasks += d.tasks.size();
  for (const auto& [id, c] : d.conclaves) {
    s.conclaves += 1;
    if (c.state == ConclaveState::Running) s.running_conclaves += 1;
  }
  for (const auto& [id, svc] : d.services) {
    s.services += 1;
    if (svc->active) s.active_services += 1;
    s.pending_calls += svc->pending;
  }
  s.service_refs += d.service_refs.size();
  for (const auto& [id, ep] : d.endpoints) {
    s.endpoints += 1;
    if (ep->state == EndpointState::Open) s.open_endpoints += 1;
  }
  std::set<const Buffer*> seen;
  for (const auto& [id, ref] : d.buffers) {
    seen.insert(ref.buffer.get());
    s.buffer_refs += 1;
  }
  s.buffers += seen.size();
  s.notifications += d.notifications.size();
  for (const auto& [id, ref] : d.notifications) s.waiters += ref.notification->waiters;
}

void Runtime::Impl::discard_task(Domain& d, uint64_t task_id) {
  std::erase_if(d.services, [&](auto& item) {
    if (item.second->owner.id != task_id) return false;
    revoke_service(d, *item.second);
    if (auto slot = d.service_slots.find(static_cast<uint32_t>(item.second->resource_id));
        slot != d.service_slots.end() && slot->second == item.second)
      d.service_slots.erase(slot);
    counters.objects_destroyed++;
    return true;
  });
  std::erase_if(d.endpoints, [&](auto& item) {
    if (item.second->owner.id != task_id) return false;
    item.second->state = EndpointState::Closed;
    counters.objects_destroyed++;
    return true;
  });
  std::erase_if(d.service_refs, [&](auto& item) { return item.second.owner.id == task_id; });
  std::erase_if(d.buffers, [&](auto& item) { return item.second.owner.id == task_id; });
  std::erase_if(d.notifications, [&](auto& item) {
    if (item.second.owner.id != task_id) return false;
    destroy_notification(*item.second.notification);
    return true;
  });
  // Conclaves owned by the task stop their services and disappear.
  for (auto it = d.conclaves.begin(); it != d.conclaves.end();) {
    if (it->second.owner.id != task_id) {
      ++it;
      continue;
    }
    for (auto& [sid, svc] : d.services)
      if (svc->conclave.id == it->first) revoke_service(d, *svc);
    std::erase_if(d.services, [&](auto& item) {
      if (item.second->conclave.id != it->first) return false;
      if (auto slot = d.service_slots.find(static_cast<uint32_t>(item.second->resource_id));
          slot != d.service_slots.end() && slot->second == item.second)
        d.service_slots.erase(slot);
      return true;
    });
    counters.objects_destroyed++;
    it = d.conclaves.erase(it);
  }
  d.tasks.erase(task_id);
  cv.notify_all();
}

Runtime::Runtime(Limits limits) : impl_(std::make_unique<Impl>(limits)) {}
Runtime::~Runtime() = default;

Result<Handle> Runtime::create_domain() {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  if (r.domains.size() >= r.limits.domains) return {Error::Exhausted};
  // The domain handle's id is allocated from a global monotonic counter so a
  // destroyed domain's handle can never alias a new domain.
  auto d = std::make_shared<Domain>();
  uint64_t id = r.next_domain++;
  d->gen = id;
  r.domains.emplace(id, std::move(d));
  return {Error::Ok, Handle{id, id}};
}

Error Runtime::destroy_domain(Handle domain) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.domain(domain);
  if (!d) return Error::CrossDomain;
  while (!d->tasks.empty()) r.discard_task(*d, *d->tasks.begin());
  r.domains.erase(domain.id);
  r.cv.notify_all();
  return Error::Ok;
}

Result<Actor> Runtime::create_task(Handle domain) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.domain(domain);
  if (!d) return {Error::CrossDomain};
  auto id = r.next_id(*d);
  if (!id) return {Error::Exhausted};
  d->tasks.insert(id.id);
  return {Error::Ok, Actor{domain, id}};
}

Error Runtime::exit_task(Actor actor) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  r.discard_task(*d.value, actor.task.id);
  r.cv.notify_all();
  return Error::Ok;
}

Stats Runtime::stats() const {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  Stats s = r.counters;
  r.counters = {};
  for (const auto& [id, d] : r.domains) Impl::count_domain(*d, s);
  return s;
}

Result<Stats> Runtime::stats(Handle domain) const {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.domain(domain);
  if (!d) return {Error::CrossDomain};
  Stats s;
  Impl::count_domain(*d, s);
  return {Error::Ok, s};
}

Result<Handle> Runtime::share(Actor owner, Handle handle, Handle target_task, uint32_t share_rights) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(owner);
  if (!d) return {d.error};
  auto& dom = *d.value;
  if (!target_task || target_task.gen != dom.gen || !dom.tasks.contains(target_task.id))
    return {Error::StaleHandle};
  if (share_rights == rights::kNone) return {Error::InvalidArgument};
  Handle give{};
  auto finish = [&](uint32_t held) -> Result<Handle> {
    if ((share_rights & ~held) != 0) return {Error::PermissionDenied};
    give = r.next_id(dom);
    if (!give) return {Error::Exhausted};
    return {Error::Ok, give};
  };
  // Service reference
  if (auto* ref = r.service_ref(dom, handle)) {
    if (ref->owner != owner.task) return {Error::PermissionDenied};
    auto res = finish(ref->cap_rights);
    if (!res) return res;
    dom.service_refs.emplace(give.id, ServiceRef{target_task, share_rights, ref->service});
    ref->service->references++;
    return res;
  }
  // Endpoint
  if (auto ep = r.endpoint(dom, handle)) {
    if (ep->owner != owner.task) return {Error::PermissionDenied};
    auto res = finish(ep->cap_rights & (rights::kSend | rights::kManage | rights::kShare));
    if (!res) return res;
    dom.endpoints.emplace(give.id, std::make_shared<Endpoint>(Endpoint{target_task, ep->service, share_rights, ep->state, 0}));
    return res;
  }
  // Buffer
  if (auto* ref = r.buffer_ref(dom, handle)) {
    if (ref->owner != owner.task) return {Error::PermissionDenied};
    auto res = finish(ref->cap_rights);
    if (!res) return res;
    dom.buffers.emplace(give.id, BufferRef{target_task, share_rights, ref->buffer});
    return res;
  }
  // Notification
  if (auto* ref = r.notification_ref(dom, handle)) {
    if (ref->owner != owner.task) return {Error::PermissionDenied};
    auto res = finish(ref->cap_rights & (rights::kSignal | rights::kWait | rights::kManage | rights::kShare));
    if (!res) return res;
    dom.notifications.emplace(give.id, NotificationRef{target_task, share_rights, ref->notification});
    return res;
  }
  return {Error::StaleHandle};
}

Error Runtime::close_handle(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto& dom = *d.value;
  // Closing any handle releases exactly that capability entry.
  if (auto it = dom.services.find(handle.id); it != dom.services.end() && handle.gen == dom.gen) {
    if (it->second->owner != actor.task) return Error::PermissionDenied;
    auto svc = it->second;
    if (auto cit = dom.conclaves.find(svc->conclave.id); cit != dom.conclaves.end())
      cit->second.services.erase(svc->id.id);
    if (auto slot = dom.service_slots.find(static_cast<uint32_t>(svc->resource_id));
        slot != dom.service_slots.end() && slot->second == svc)
      dom.service_slots.erase(slot);
    dom.services.erase(it);
    r.revoke_service(dom, *svc);
    r.counters.objects_destroyed++;
    return Error::Ok;
  }
  if (auto it = dom.service_refs.find(handle.id); it != dom.service_refs.end() && handle.gen == dom.gen) {
    if (it->second.owner != actor.task) return Error::PermissionDenied;
    auto svc = it->second.service;
    dom.service_refs.erase(it);
    svc->references--;
    return Error::Ok;
  }
  if (auto it = dom.endpoints.find(handle.id); it != dom.endpoints.end() && handle.gen == dom.gen) {
    if (it->second->owner != actor.task) return Error::PermissionDenied;
    if (it->second->state != EndpointState::Closed) return Error::InvalidState;  // must close first
    dom.endpoints.erase(it);
    r.counters.objects_destroyed++;
    return Error::Ok;
  }
  if (auto it = dom.buffers.find(handle.id); it != dom.buffers.end() && handle.gen == dom.gen) {
    if (it->second.owner != actor.task) return Error::PermissionDenied;
    dom.buffers.erase(it);
    r.counters.objects_destroyed++;
    return Error::Ok;
  }
  if (auto it = dom.notifications.find(handle.id); it != dom.notifications.end() && handle.gen == dom.gen) {
    if (it->second.owner != actor.task) return Error::PermissionDenied;
    auto note = it->second.notification;
    dom.notifications.erase(it);
    r.destroy_notification(*note);
    return Error::Ok;
  }
  if (auto it = dom.conclaves.find(handle.id); it != dom.conclaves.end() && handle.gen == dom.gen) {
    if (it->second.owner != actor.task) return Error::PermissionDenied;
    if (it->second.state != ConclaveState::Created && it->second.state != ConclaveState::Stopped &&
        it->second.state != ConclaveState::Failed)
      return Error::InvalidState;
    dom.conclaves.erase(it);
    r.counters.objects_destroyed++;
    return Error::Ok;
  }
  return Error::StaleHandle;
}

}  // namespace idroid::exclave_rt