// SPDX-License-Identifier: GPL-3.0-or-later
#include "state.h"

#include <algorithm>

namespace exclave {
namespace {
bool fixture_name(std::string_view name) {
  constexpr std::string_view prefix = "test.exclaves.";
  return name.size() > prefix.size() && name.size() <= 128 && name.starts_with(prefix) &&
      std::all_of(name.begin() + prefix.size(), name.end(), [](char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') ||
               ch == '-' || ch == '_' || ch == '.';
      });
}
}
Result<Handle> Runtime::register_service(Actor actor, Handle conclave, std::string_view domain,
                                         std::string_view name, ServiceType type) {
  if (!fixture_name(domain) || !fixture_name(name)) return {Error::PermissionDenied};
  if (type != ServiceType::Fixture) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto obj = r.owned_conclave(*c.value, actor, conclave);
  if (!obj) return {obj.error};
  if (obj.value->state != ConclaveState::Started) return {Error::ConclaveNotStarted};
  for (const auto& [id, svc] : c.value->services) {
    if (svc->domain == domain && svc->name == name) return {Error::Conflict};
  }
  auto id = r.allocate(c.value.get());
  if (!id) return {Error::ResourceExhausted};
  c.value->services.emplace(id.id, std::make_shared<Impl::Service>(
      Impl::Service{actor.task, id, conclave, std::string(domain), std::string(name), type}));
  return {Error::Ok, id};
}
Result<Handle> Runtime::lookup_service(Actor actor, std::string_view domain,
                                       std::string_view name, ServiceType type) {
  if (!fixture_name(domain) || !fixture_name(name)) return {Error::PermissionDenied};
  if (type != ServiceType::Fixture) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  for (const auto& [id, svc] : c.value->services) {
    if (svc->domain != domain || svc->name != name || svc->type != type) continue;
    auto lease = r.allocate(c.value.get());
    if (!lease) return {Error::ResourceExhausted};
    c.value->references.emplace(lease.id, Impl::Ref<Impl::Service>{actor.task, svc});
    return {Error::Ok, lease};
  }
  return {Error::ServiceNotFound};
}
Result<ServiceInfo> Runtime::service_info(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto it = r.valid(h) ? c.value->references.find(h.id) : c.value->references.end();
  if (it == c.value->references.end()) return {Error::StaleHandle};
  if (it->second.owner != actor.task) return {Error::PermissionDenied};
  const auto& svc = it->second.object;
  return {Error::Ok, {svc->id, actor.context, svc->conclave, svc->type,
                      static_cast<size_t>(svc.use_count()), svc->active}};
}
Error Runtime::release_service_reference(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto it = r.valid(h) ? c.value->references.find(h.id) : c.value->references.end();
  if (it == c.value->references.end()) return Error::StaleHandle;
  if (it->second.owner != actor.task) return Error::PermissionDenied;
  c.value->references.erase(it);
  return Error::Ok;
}
void Runtime::Impl::revoke(Context& c, Service& svc) {
  svc.active = false;
  for (auto& [id, endpoint] : c.endpoints) {
    if (endpoint->service.get() == &svc) endpoint->state = EndpointState::Closed;
  }
}
Error Runtime::unregister_service(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto it = r.valid(h) ? c.value->services.find(h.id) : c.value->services.end();
  if (it == c.value->services.end()) return Error::ServiceNotFound;
  if (it->second->owner != actor.task) return Error::PermissionDenied;
  Impl::revoke(*c.value, *it->second);
  c.value->services.erase(it);
  r.changed.notify_all();
  return Error::Ok;
}
Result<std::shared_ptr<Runtime::Impl::Endpoint>> Runtime::Impl::endpoint(Context& c, Actor actor, Handle h) {
  auto it = valid(h) ? c.endpoints.find(h.id) : c.endpoints.end();
  if (it == c.endpoints.end()) return {Error::EndpointInvalid};
  if (it->second->owner != actor.task) return {Error::PermissionDenied};
  return {Error::Ok, it->second};
}
Result<Handle> Runtime::create_endpoint(Actor actor, Handle reference) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto it = r.valid(reference) ? c.value->references.find(reference.id) : c.value->references.end();
  if (it == c.value->references.end()) return {Error::StaleHandle};
  if (it->second.owner != actor.task) return {Error::PermissionDenied};
  if (!it->second.object->active) return {Error::ServiceExited};
  auto id = r.allocate(c.value.get());
  if (!id) return {Error::ResourceExhausted};
  c.value->endpoints.emplace(id.id, std::make_shared<Impl::Endpoint>(
      Impl::Endpoint{actor.task, it->second.object}));
  return {Error::Ok, id};
}
Error Runtime::bind_endpoint(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto ep = r.endpoint(*c.value, actor, h);
  if (!ep) return ep.error;
  if (!ep.value->service->active) return Error::ServiceExited;
  if (ep.value->state != EndpointState::Created) return Error::InvalidState;
  ep.value->state = EndpointState::Bound;
  return Error::Ok;
}
Error Runtime::activate_endpoint(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto ep = r.endpoint(*c.value, actor, h);
  if (!ep) return ep.error;
  if (!ep.value->service->active) return Error::ServiceExited;
  if (ep.value->state != EndpointState::Bound) return Error::InvalidState;
  ep.value->state = EndpointState::Active;
  return Error::Ok;
}
Error Runtime::close_endpoint(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto ep = r.endpoint(*c.value, actor, h);
  if (!ep) return ep.error;
  if (ep.value->state == EndpointState::Closing || ep.value->state == EndpointState::Closed)
    return Error::EndpointClosed;
  ep.value->state = ep.value->pending ? EndpointState::Closing : EndpointState::Closed;
  r.changed.notify_all();
  return Error::Ok;
}
Error Runtime::release_endpoint(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto ep = r.endpoint(*c.value, actor, h);
  if (!ep) return ep.error;
  if (ep.value->state != EndpointState::Closed) return Error::InvalidState;
  c.value->endpoints.erase(h.id);
  return Error::Ok;
}
Result<EndpointInfo> Runtime::endpoint_info(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto ep = r.endpoint(*c.value, actor, h);
  if (!ep) return {ep.error};
  return {Error::Ok, {ep.value->state, ep.value->service->id,
                      static_cast<size_t>(ep.value.use_count() - 1)}};
}
} // namespace exclave
