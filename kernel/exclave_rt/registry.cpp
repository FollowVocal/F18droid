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
  const uint32_t rid = r.alloc_service_resource_id(dom);
  if (!rid) return {Error::Exhausted};
  auto svc = std::make_shared<Service>();
  svc->id = id;
  svc->owner = actor.task;
  svc->conclave = conclave;
  svc->resource_id = rid;
  svc->name = std::string(name);
  svc->handler = handler;
  svc->handler_ctx = ctx;
  dom.services.emplace(id.id, svc);
  dom.service_slots.emplace(rid, svc);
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
  if (auto it = dom.services.find(svc->id.id); it != dom.services.end() && it->second == svc) {
    dom.services.erase(it);
    if (auto slot = dom.service_slots.find(static_cast<uint32_t>(svc->resource_id));
        slot != dom.service_slots.end() && slot->second == svc)
      dom.service_slots.erase(slot);
  } else if (auto* ref = r.service_ref(dom, service_ref)) {
    ref->service->active = false;  // reference handle cannot erase; treat as revoke
  }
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
  return {Error::Ok, ServiceInfo{svc->id, svc->owner, svc->conclave, svc->resource_id, svc->references,
                                 svc->pending, svc->active}};
}

Result<ServiceInfo> Runtime::service_find_by_name(Actor actor, std::string_view name) const {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  std::shared_ptr<Service> inactive;
  for (const auto& [id, svc] : d.value->services) {
    if (svc->name != name) continue;
    if (svc->active)
      return {Error::Ok, ServiceInfo{svc->id, svc->owner, svc->conclave, svc->resource_id, svc->references,
                                     svc->pending, svc->active}};
    if (!inactive) inactive = svc;
  }
  if (inactive)
    return {Error::Ok, ServiceInfo{inactive->id, inactive->owner, inactive->conclave, inactive->resource_id,
                                   inactive->references, inactive->pending, inactive->active}};
  return {Error::NotFound};
}

Result<ServiceInfo> Runtime::service_find_by_resource_id(Actor actor, Handle conclave,
                                                         uint64_t resource_id) const {
  if (resource_id >= kServiceResourceIdMax) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto it = d.value->service_slots.find(static_cast<uint32_t>(resource_id));
  if (it == d.value->service_slots.end()) return {Error::NotFound};
  const auto& svc = it->second;
  if (svc->conclave != conclave) return {Error::NotFound};
  if (!svc->active) return {Error::Exited};
  return {Error::Ok, ServiceInfo{svc->id, svc->owner, svc->conclave, svc->resource_id, svc->references,
                                 svc->pending, svc->active}};
}

Result<Reply> Runtime::service_dispatch(Actor actor, Handle conclave, uint64_t resource_id,
                                        std::span<const uint8_t> request) {
  if (resource_id >= kServiceResourceIdMax) return {Error::InvalidArgument};
  auto& r = *impl_;
  Handler handler = nullptr;
  void* ctx = nullptr;
  std::shared_ptr<Service> svc;
  {
    std::lock_guard lock(r.mu);
    auto d = r.access(actor);
    if (!d) return {d.error};
    auto it = d.value->service_slots.find(static_cast<uint32_t>(resource_id));
    if (it == d.value->service_slots.end() || it->second->conclave != conclave)
      return {Error::NotFound};
    svc = it->second;
    if (!svc->active) return {Error::Exited};
    if (!svc->handler) return {Error::Unsupported};
    handler = svc->handler;
    ctx = svc->handler_ctx;
  }
  Bytes reply;
  Error status = handler(ctx, request, reply);
  {
    std::lock_guard lock(r.mu);
    // A service revoked (or task exited) while its handler was running must
    // not report success to the caller.
    if (!svc->active) return {Error::Exited};
    auto d = r.domain(actor.domain);
    if (!d || !d->tasks.contains(actor.task.id)) return {Error::Exited};
    auto cit = d->conclaves.find(svc->conclave.id);
    if (cit == d->conclaves.end() || cit->second.state != ConclaveState::Running) return {Error::Exited};
    r.counters.replies++;
  }
  return {Error::Ok, Reply{status, std::move(reply)}};
}

// --- static resource table (production: empty) ------------------------------
Result<uint64_t> Runtime::declare_static_conclave(std::string_view name) {
  if (!valid_service_name(name) || name.size() > 127) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  if (r.static_conclaves.contains(std::string(name))) return {Error::Conflict};
  const uint64_t id = r.next_static_resource_id++;
  StaticConclaveDecl decl;
  decl.resource_id = id;
  decl.name = std::string(name);
  r.static_conclaves.emplace(decl.name, std::move(decl));
  return {Error::Ok, id};
}

Error Runtime::declare_static_service(std::string_view conclave_name, std::string_view service_name,
                                      Handler handler, void* ctx) {
  if (!handler || !valid_service_name(service_name) || service_name.size() > 127)
    return Error::InvalidArgument;
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto it = r.static_conclaves.find(std::string(conclave_name));
  if (it == r.static_conclaves.end()) return Error::NotFound;
  for (const auto& s : it->second.services)
    if (s.name == service_name) return Error::Conflict;
  it->second.services.push_back(StaticServiceDecl{std::string(service_name), handler, ctx});
  return Error::Ok;
}

bool Runtime::has_static_conclave(std::string_view name) const {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  return r.static_conclaves.contains(std::string(name));
}

}  // namespace idroid::exclave_rt
