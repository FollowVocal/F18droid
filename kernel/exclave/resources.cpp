// SPDX-License-Identifier: GPL-3.0-or-later
#include "state.h"

#include <algorithm>
#include <limits>

namespace exclave {

Result<Handle> Runtime::create_buffer(Actor actor, BufferType type, size_t size, bool read_only) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  if (!size || (type != BufferType::Bytes && type != BufferType::Words) ||
      (type == BufferType::Words && size % 4)) return {Error::InvalidArgument};
  if (size > r.limits.max_buffer_bytes) return {Error::ResourceExhausted};
  auto id = r.allocate(c.value.get());
  if (!id) return {Error::ResourceExhausted};
  c.value->buffers.emplace(id.id, Impl::Ref<Impl::Buffer>{actor.task,
      std::make_shared<Impl::Buffer>(Impl::Buffer{type, read_only, Bytes(size)})});
  return {Error::Ok, id};
}
Result<Handle> Runtime::retain_buffer(Actor actor, Handle h, BufferType expected) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto it = r.valid(h) ? c.value->buffers.find(h.id) : c.value->buffers.end();
  if (it == c.value->buffers.end()) return {Error::StaleHandle};
  if (it->second.owner != actor.task) return {Error::PermissionDenied};
  if (it->second.object->type != expected) return {Error::InvalidArgument};
  auto id = r.allocate(c.value.get());
  if (!id) return {Error::ResourceExhausted};
  c.value->buffers.emplace(id.id, it->second);
  return {Error::Ok, id};
}
Result<size_t> Runtime::buffer_references(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto it = r.valid(h) ? c.value->buffers.find(h.id) : c.value->buffers.end();
  if (it == c.value->buffers.end()) return {Error::StaleHandle};
  if (it->second.owner != actor.task) return {Error::PermissionDenied};
  return {Error::Ok, static_cast<size_t>(it->second.object.use_count())};
}
Error Runtime::copyin(Actor actor, Handle h, size_t offset, std::span<const uint8_t> data) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto it = r.valid(h) ? c.value->buffers.find(h.id) : c.value->buffers.end();
  if (it == c.value->buffers.end()) return Error::StaleHandle;
  if (it->second.owner != actor.task) return Error::PermissionDenied;
  auto& b = *it->second.object;
  if (b.read_only) return Error::ReadOnly;
  if (offset > b.bytes.size() || data.size() > b.bytes.size() - offset) return Error::OutOfBounds;
  if (b.type == BufferType::Words && (offset % 4 || data.size() % 4)) return Error::InvalidArgument;
  std::copy(data.begin(), data.end(), b.bytes.begin() + offset);
  return Error::Ok;
}
Result<Bytes> Runtime::copyout(Actor actor, Handle h, size_t offset, size_t size) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto it = r.valid(h) ? c.value->buffers.find(h.id) : c.value->buffers.end();
  if (it == c.value->buffers.end()) return {Error::StaleHandle};
  if (it->second.owner != actor.task) return {Error::PermissionDenied};
  const auto& b = *it->second.object;
  if (offset > b.bytes.size() || size > b.bytes.size() - offset) return {Error::OutOfBounds};
  if (b.type == BufferType::Words && (offset % 4 || size % 4)) return {Error::InvalidArgument};
  return {Error::Ok, Bytes(b.bytes.begin() + offset, b.bytes.begin() + offset + size)};
}
Error Runtime::release_buffer(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto it = r.valid(h) ? c.value->buffers.find(h.id) : c.value->buffers.end();
  if (it == c.value->buffers.end()) return Error::StaleHandle;
  if (it->second.owner != actor.task) return Error::PermissionDenied;
  c.value->buffers.erase(it);
  return Error::Ok;
}

Result<Handle> Runtime::create_notification(Actor actor) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto id = r.allocate(c.value.get());
  if (!id) return {Error::ResourceExhausted};
  c.value->notifications.emplace(id.id,
      std::make_shared<Impl::Notification>(Impl::Notification{actor.task}));
  return {Error::Ok, id};
}
Result<Handle> Runtime::register_notification(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto it = r.valid(h) ? c.value->notifications.find(h.id) : c.value->notifications.end();
  if (it == c.value->notifications.end()) return {Error::StaleHandle};
  auto id = r.allocate(c.value.get());
  if (!id) return {Error::ResourceExhausted};
  c.value->subscriptions.emplace(id.id, std::make_shared<Impl::Subscription>(
      Impl::Subscription{actor.task, it->second, it->second->sequence}));
  return {Error::Ok, id};
}
Error Runtime::signal(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto it = r.valid(h) ? c.value->notifications.find(h.id) : c.value->notifications.end();
  if (it == c.value->notifications.end()) return Error::StaleHandle;
  if (it->second->owner != actor.task) return Error::PermissionDenied;
  if (it->second->sequence == std::numeric_limits<uint64_t>::max()) return Error::ResourceExhausted;
  ++it->second->sequence;
  r.changed.notify_all();
  return Error::Ok;
}
Result<std::shared_ptr<Runtime::Impl::Subscription>> Runtime::Impl::subscription(
    Context& c, Actor actor, Handle h) {
  auto it = valid(h) ? c.subscriptions.find(h.id) : c.subscriptions.end();
  if (it == c.subscriptions.end()) return {Error::StaleHandle};
  if (it->second->owner != actor.task) return {Error::PermissionDenied};
  return {Error::Ok, it->second};
}
Result<uint64_t> Runtime::wait(Actor actor, Handle h, std::chrono::milliseconds timeout) {
  if (timeout.count() < 0 || timeout > std::chrono::hours(1)) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::unique_lock lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto sub = r.subscription(*c.value, actor, h);
  if (!sub) return {sub.error};
  if (sub.value->waiting) return {Error::Conflict};
  sub.value->waiting = true;
  ++c.value->waiters;
  bool ready = r.changed.wait_for(lock, timeout, [&] {
    return sub.value->cancelled || !sub.value->registered || !sub.value->notification->alive ||
           sub.value->observed != sub.value->notification->sequence;
  });
  --c.value->waiters;
  sub.value->waiting = false;
  if (!r.get_context(actor.context)) return {Error::ContextClosed};
  if (!sub.value->registered || !sub.value->notification->alive) return {Error::StaleHandle};
  if (sub.value->cancelled) {
    sub.value->cancelled = false;
    return {Error::Cancelled};
  }
  if (!ready) return {Error::Timeout};
  sub.value->observed = sub.value->notification->sequence;
  return {Error::Ok, sub.value->observed};
}
Error Runtime::cancel_wait(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto sub = r.subscription(*c.value, actor, h);
  if (!sub) return sub.error;
  if (!sub.value->waiting || sub.value->cancelled) return Error::InvalidState;
  sub.value->cancelled = true;
  r.changed.notify_all();
  return Error::Ok;
}
Error Runtime::unregister_notification(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto sub = r.subscription(*c.value, actor, h);
  if (!sub) return sub.error;
  sub.value->registered = false;
  c.value->subscriptions.erase(h.id);
  r.changed.notify_all();
  return Error::Ok;
}
void Runtime::Impl::shutdown_notification(Context& c, Notification& note) {
  note.alive = false;
  std::erase_if(c.subscriptions, [&note](const auto& entry) {
    return entry.second->notification.get() == &note;
  });
}
Error Runtime::destroy_notification(Actor actor, Handle h) {
  auto& r = *impl_;
  std::lock_guard lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return c.error;
  auto it = r.valid(h) ? c.value->notifications.find(h.id) : c.value->notifications.end();
  if (it == c.value->notifications.end()) return Error::StaleHandle;
  if (it->second->owner != actor.task) return Error::PermissionDenied;
  Impl::shutdown_notification(*c.value, *it->second);
  c.value->notifications.erase(it);
  r.changed.notify_all();
  return Error::Ok;
}
} // namespace exclave
