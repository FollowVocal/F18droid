// SPDX-License-Identifier: GPL-3.0-or-later
#include "internal.h"

#include <algorithm>

namespace idroid::exclave_rt {
namespace {
bool valid_service_name(std::string_view name) {
  if (name.empty() || name.size() > 128) return false;
  for (char ch : name) {
    const bool ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') ||
                    ch == '.' || ch == '-' || ch == '_';
    if (!ok) return false;
  }
  return true;
}
}  // namespace

Result<std::shared_ptr<Service>> Runtime::Impl::resolve_service(Domain& d, Handle h, Handle task,
                                                                uint32_t need) const {
  if (!h || h.gen != d.gen) return {Error::StaleHandle};
  if (auto it = d.services.find(h.id); it != d.services.end()) {
    if (it->second->owner != task) return {Error::PermissionDenied};
    return {Error::Ok, it->second};
  }
  if (auto* ref = service_ref(d, h)) {
    if (ref->owner != task) return {Error::PermissionDenied};
    if ((need & ~ref->cap_rights) != 0) return {Error::PermissionDenied};
    return {Error::Ok, ref->service};
  }
  return {Error::StaleHandle};
}

Result<Handle> Runtime::service_register(Actor actor, Handle conclave, std::string_view name, Handler handler,
                                         void* ctx) {
  if (!valid_service_name(name)) return {Error::InvalidArgument};
  if (!handler) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto& dom = *d.value;
  auto cit = dom.conclaves.find(conclave.id);
  if (cit == dom.conclaves.end() || conclave.gen != dom.gen) return {Error::StaleHandle};
  if (cit->second.owner != actor.task) return {Error::PermissionDenied};
  if (cit->second.state != ConclaveState::Running) return {Error::InvalidState};
  for (const auto& [id, svc] : dom.services)
    if (svc->active && svc->name == name) return {Error::Conflict};
  auto id = r.next_id(dom);
  if (!id) return {Error::Exhausted};
  auto svc = std::make_shared<Service>();
  svc->id = id;
  svc->owner = actor.task;
  svc->conclave = conclave;
  svc->name = std::string(name);
  svc->handler = handler;
  svc->handler_ctx = ctx;
  dom.services.emplace(id.id, svc);
  cit->second.services.insert(id.id);
  return {Error::Ok, id};
}

Result<Handle> Runtime::service_lookup(Actor actor, std::string_view name, uint32_t lookup_rights) {
  if (lookup_rights == rights::kNone) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto& dom = *d.value;
  std::shared_ptr<Service> found;
  for (const auto& [id, svc] : dom.services) {
    if (svc->active && svc->name == name) {
      found = svc;
      break;
    }
  }
  if (!found) return {Error::NotFound};
  auto id = r.next_id(dom);
  if (!id) return {Error::Exhausted};
  const uint32_t cap = lookup_rights & (rights::kSend | rights::kManage | rights::kShare);
  if (cap == rights::kNone) return {Error::InvalidArgument};
  dom.service_refs.emplace(id.id, ServiceRef{actor.task, cap, found});
  found->references++;
  return {Error::Ok, id};
}

Error Runtime::service_unregister(Actor actor, Handle service_ref) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto& dom = *d.value;
  auto res = r.resolve_service(dom, service_ref, actor.task, rights::kManage);
  if (!res) return res.error;
  auto svc = res.value;
  if (auto it = dom.services.find(svc->id.id); it != dom.services.end() && it->second == svc)
    dom.services.erase(it);
  else if (auto* ref = r.service_ref(dom, service_ref))
    ref->service->active = false;  // reference handle cannot erase; treat as revoke
  r.revoke_service(dom, *svc);
  return Error::Ok;
}

Error Runtime::service_release(Actor actor, Handle service_ref) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto& dom = *d.value;
  auto* ref = r.service_ref(dom, service_ref);
  if (!ref) return Error::StaleHandle;
  if (ref->owner != actor.task) return Error::PermissionDenied;
  auto svc = ref->service;
  dom.service_refs.erase(service_ref.id);
  if (svc->references) svc->references--;
  return Error::Ok;
}

Result<ServiceInfo> Runtime::service_info(Actor actor, Handle service_ref) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto res = r.resolve_service(*d.value, service_ref, actor.task, rights::kNone);
  if (!res) return {res.error};
  const auto& svc = res.value;
  return {Error::Ok, ServiceInfo{svc->id, svc->owner, svc->conclave, svc->references, svc->pending,
                                 svc->active}};
}

}  // namespace idroid::exclave_rt
