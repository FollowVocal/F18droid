// SPDX-License-Identifier: GPL-3.0-or-later
#include "state.h"

namespace exclave {

Result<Runtime::Impl::Conclave*> Runtime::Impl::owned_conclave(Context& c, Actor actor, Handle h) {
  auto it = valid(h) ? c.conclaves.find(h.id) : c.conclaves.end();
  if (it == c.conclaves.end()) return {Error::StaleHandle};
  if (it->second.owner != actor.task) return {Error::PermissionDenied};
  return {Error::Ok, &it->second};
}
Result<Handle> Runtime::create_conclave(Actor actor) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto id = r.allocate(c.value.get());
  if (!id) return {Error::ResourceExhausted};
  c.value->conclaves.emplace(id.id, Impl::Conclave{actor.task});
  return {Error::Ok, id};
}
Error Runtime::attach(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto object = r.owned_conclave(*c.value, actor, h);
  if (!object) return object.error;
  auto& state = object.value->state;
  if (state != ConclaveState::Created && state != ConclaveState::Unbound) return Error::InvalidState;
  state = ConclaveState::Bound;
  return Error::Ok;
}
Error Runtime::detach(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto object = r.owned_conclave(*c.value, actor, h);
  if (!object) return object.error;
  auto& state = object.value->state;
  if (state != ConclaveState::Bound && state != ConclaveState::Stopped &&
      state != ConclaveState::Failed) return Error::InvalidState;
  state = ConclaveState::Unbound;
  return Error::Ok;
}
Error Runtime::start(Actor actor, Handle h, bool fail_fixture_start) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto object = r.owned_conclave(*c.value, actor, h);
  if (!object) return object.error;
  auto& state = object.value->state;
  if (state != ConclaveState::Bound && state != ConclaveState::Stopped) return Error::InvalidState;
  state = ConclaveState::Starting;
  object.value->failure = fail_fixture_start ? Error::ResourceExhausted : Error::Ok;
  state = fail_fixture_start ? ConclaveState::Failed : ConclaveState::Started;
  return object.value->failure;
}
Error Runtime::stop(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto object = r.owned_conclave(*c.value, actor, h);
  if (!object) return object.error;
  if (object.value->state != ConclaveState::Started) return Error::InvalidState;
  object.value->state = ConclaveState::Stopping;
  for (auto it = c.value->services.begin(); it != c.value->services.end();) {
    if (it->second->conclave == h) {
      Impl::revoke(*c.value, *it->second);
      it = c.value->services.erase(it);
    } else ++it;
  }
  object.value->state = ConclaveState::Stopped;
  r.changed.notify_all();
  return Error::Ok;
}
Error Runtime::release_conclave(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto object = r.owned_conclave(*c.value, actor, h);
  if (!object) return object.error;
  auto& state = object.value->state;
  if (state != ConclaveState::Created && state != ConclaveState::Unbound) return Error::InvalidState;
  state = ConclaveState::Released;
  c.value->conclaves.erase(h.id);
  return Error::Ok;
}
Result<ConclaveInfo> Runtime::conclave_info(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto object = r.owned_conclave(*c.value, actor, h);
  if (!object) return {object.error};
  auto state = object.value->state;
  const bool bound = state != ConclaveState::Created && state != ConclaveState::Unbound;
  std::vector<Handle> resources;
  for (const auto& [id, service] : c.value->services) {
    if (service->conclave == h) resources.push_back(service->id);
  }
  return {Error::Ok, {h, actor.context, actor.task, state, 1u + bound + resources.size(),
                      std::move(resources), object.value->failure}};
}
} // namespace exclave
