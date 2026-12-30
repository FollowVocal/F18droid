// SPDX-License-Identifier: GPL-3.0-or-later
#include "internal.h"

namespace idroid::exclave_rt {
namespace {
bool valid_notification_name(std::string_view name) {
  if (name.size() > 128) return false;
  for (char ch : name) {
    const unsigned char u = static_cast<unsigned char>(ch);
    if (ch == '\0' || u < 0x20 || u == 0x7f) return false;
  }
  return true;
}
}  // namespace

Result<Handle> Runtime::notification_create(Actor actor, std::string_view name) {
  if (!valid_notification_name(name)) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto id = r.next_id(*d.value);
  if (!id) return {Error::Exhausted};
  auto n = std::make_shared<Notification>();
  n->owner = actor.task;
  n->name = std::string(name);
  d.value->notifications.emplace(id.id, NotificationRef{actor.task, rights::kSignal | rights::kWait | rights::kManage | rights::kShare, n});
  return {Error::Ok, id};
}

Error Runtime::notification_signal(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto* ref = r.notification_ref(*d.value, handle);
  if (!ref) return Error::StaleHandle;
  if (ref->owner != actor.task) return Error::PermissionDenied;
  if ((ref->cap_rights & rights::kSignal) == 0) return Error::PermissionDenied;
  if (!ref->notification->alive) return Error::Exited;
  ref->notification->sequence++;
  r.cv.notify_all();
  return Error::Ok;
}

Result<uint64_t> Runtime::notification_wait(Actor actor, Handle handle, uint64_t* observed,
                                            std::chrono::milliseconds timeout) {
  auto& r = *impl_;
  std::unique_lock lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto* ref = r.notification_ref(*d.value, handle);
  if (!ref) return {Error::StaleHandle};
  if (ref->owner != actor.task) return {Error::PermissionDenied};
  if ((ref->cap_rights & rights::kWait) == 0) return {Error::PermissionDenied};
  auto n = ref->notification;
  // With an observed sequence the call returns immediately when the object has
  // already moved past it; without one it blocks until the next signal.
  const uint64_t start = observed ? *observed : n->sequence;
  auto ready = [&] { return !n->alive || n->sequence != start; };
  n->waiters++;
  bool got = true;
  if (timeout.count() < 0) {
    r.cv.wait(lock, ready);
  } else if (timeout.count() == 0) {
    got = ready();
  } else {
    got = r.cv.wait_for(lock, timeout, ready);
  }
  if (n->waiters) n->waiters--;
  if (!n->alive) return {Error::Exited};
  if (!got) return {Error::Timeout};
  if (observed) *observed = n->sequence;
  return {Error::Ok, n->sequence};
}

uint64_t Runtime::notification_sequence(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return 0;
  auto* ref = r.notification_ref(*d.value, handle);
  if (!ref || ref->owner != actor.task) return 0;
  return ref->notification->sequence;
}

Error Runtime::notification_destroy(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto& dom = *d.value;
  auto it = dom.notifications.find(handle.id);
  if (it == dom.notifications.end() || handle.gen != dom.gen) return Error::StaleHandle;
  if (it->second.owner != actor.task) return Error::PermissionDenied;
  auto n = it->second.notification;
  dom.notifications.erase(it);
  r.destroy_notification(*n);
  return Error::Ok;
}

}  // namespace idroid::exclave_rt
