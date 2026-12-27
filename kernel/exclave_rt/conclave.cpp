// SPDX-License-Identifier: GPL-3.0-or-later
#include "internal.h"

namespace idroid::exclave_rt {

Result<Handle> Runtime::conclave_create(Actor actor) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto id = r.next_id(*d.value);
  if (!id) return {Error::Exhausted};
  Conclave c;
  c.owner = actor.task;
  d.value->conclaves.emplace(id.id, std::move(c));
  return {Error::Ok, id};
}

void Runtime::set_conclave_backend(Backend backend, void* ctx) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  r.backend = backend;
  r.backend_ctx = ctx;
}

bool Runtime::has_conclave_backend() const {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  return r.backend != nullptr;
}

Error Runtime::conclave_start(Actor actor, Handle handle) {
  // A Conclave only runs when an execution backend accepts the transition.
  // This runtime has none by default (no ExclaveCore image, no secure
  // coprocessor), so a start request records the failure on the object and
  // reports Error::Unsupported instead of pretending the Conclave is running.
  auto& r = *impl_;
  Backend backend = nullptr;
  void* backend_ctx = nullptr;
  {
    std::lock_guard lock(r.mu);
    auto d = r.access(actor);
    if (!d) return d.error;
    auto& dom = *d.value;
    auto it = dom.conclaves.find(handle.id);
    if (it == dom.conclaves.end() || handle.gen != dom.gen) return Error::StaleHandle;
    if (it->second.owner != actor.task) return Error::PermissionDenied;
    if (it->second.state != ConclaveState::Created && it->second.state != ConclaveState::Stopped)
      return Error::InvalidState;
    it->second.state = ConclaveState::Starting;
    backend = r.backend;
    backend_ctx = r.backend_ctx;
  }
  const Error rc = backend ? backend(backend_ctx, handle, true) : Error::Unsupported;
  {
    std::lock_guard lock(r.mu);
    auto d = r.domain(actor.domain);
    if (d) {
      auto it = d->conclaves.find(handle.id);
      if (it != d->conclaves.end() && handle.gen == d->gen && it->second.owner == actor.task) {
        it->second.state = rc == Error::Ok ? ConclaveState::Running : ConclaveState::Failed;
        it->second.last_error = rc;
      }
    }
    r.cv.notify_all();
  }
  return rc;
}

Error Runtime::conclave_stop(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto& dom = *d.value;
  auto it = dom.conclaves.find(handle.id);
  if (it == dom.conclaves.end() || handle.gen != dom.gen) return Error::StaleHandle;
  if (it->second.owner != actor.task) return Error::PermissionDenied;
  auto& c = it->second;
  if (c.state == ConclaveState::Stopped) return Error::Ok;
  if (c.state != ConclaveState::Created && c.state != ConclaveState::Failed &&
      c.state != ConclaveState::Running)
    return Error::InvalidState;
  c.state = ConclaveState::Stopping;
  // Services registered by this Conclave are revoked; callers waiting on them
  // wake with Error::Exited.
  for (const auto sid : c.services) {
    auto sit = dom.services.find(sid);
    if (sit != dom.services.end()) r.revoke_service(dom, *sit->second);
  }
  c.state = ConclaveState::Stopped;
  r.cv.notify_all();
  return Error::Ok;
}

Error Runtime::conclave_destroy(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto& dom = *d.value;
  auto it = dom.conclaves.find(handle.id);
  if (it == dom.conclaves.end() || handle.gen != dom.gen) return Error::StaleHandle;
  if (it->second.owner != actor.task) return Error::PermissionDenied;
  if (it->second.state == ConclaveState::Running || it->second.state == ConclaveState::Starting)
    return Error::InvalidState;
  dom.conclaves.erase(it);
  r.counters.objects_destroyed++;
  return Error::Ok;
}

Result<ConclaveInfo> Runtime::conclave_info(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto& dom = *d.value;
  auto it = dom.conclaves.find(handle.id);
  if (it == dom.conclaves.end() || handle.gen != dom.gen) return {Error::StaleHandle};
  if (it->second.owner != actor.task) return {Error::PermissionDenied};
  size_t services = 0;
  for (const auto sid : it->second.services) {
    auto sit = dom.services.find(sid);
    if (sit != dom.services.end() && sit->second->active) services++;
  }
  return {Error::Ok, ConclaveInfo{handle, actor.task, it->second.state, it->second.last_error, services}};
}

}  // namespace idroid::exclave_rt
