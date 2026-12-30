// SPDX-License-Identifier: GPL-3.0-or-later
#include "internal.h"

#include <cstring>

namespace idroid::exclave_rt {

Result<Handle> Runtime::buffer_create(Actor actor, size_t size, bool read_only) {
  auto& r = *impl_;
  if (size == 0 || size > r.limits.max_buffer_bytes) return {Error::InvalidArgument};
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto id = r.next_id(*d.value);
  if (!id) return {Error::Exhausted};
  auto buf = std::make_shared<Buffer>();
  buf->size = size;
  buf->read_only = read_only;
  buf->data.assign(size, 0);
  uint32_t cap = rights::kRead | rights::kShare;
  if (!read_only) cap |= rights::kWrite;
  d.value->buffers.emplace(id.id, BufferRef{actor.task, cap, buf});
  return {Error::Ok, id};
}

Error Runtime::buffer_write(Actor actor, Handle handle, size_t offset, std::span<const uint8_t> data) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto* ref = r.buffer_ref(*d.value, handle);
  if (!ref) return Error::StaleHandle;
  if (ref->owner != actor.task) return Error::PermissionDenied;
  if ((ref->cap_rights & rights::kWrite) == 0) return Error::PermissionDenied;
  if (ref->buffer->read_only) return Error::ReadOnly;
  // Overflow-safe bounds check: offset and length must both fit in the buffer.
  if (offset > ref->buffer->size || data.size() > ref->buffer->size - offset) return Error::OutOfBounds;
  if (!data.empty()) std::memcpy(ref->buffer->data.data() + offset, data.data(), data.size());
  ref->buffer->writes++;
  return Error::Ok;
}

Result<Bytes> Runtime::buffer_read(Actor actor, Handle handle, size_t offset, size_t length) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto* ref = r.buffer_ref(*d.value, handle);
  if (!ref) return {Error::StaleHandle};
  if (ref->owner != actor.task) return {Error::PermissionDenied};
  if ((ref->cap_rights & rights::kRead) == 0) return {Error::PermissionDenied};
  if (offset > ref->buffer->size || length > ref->buffer->size - offset) return {Error::OutOfBounds};
  Bytes out(ref->buffer->data.begin() + static_cast<std::ptrdiff_t>(offset),
            ref->buffer->data.begin() + static_cast<std::ptrdiff_t>(offset + length));
  return {Error::Ok, std::move(out)};
}

Error Runtime::buffer_release(Actor actor, Handle handle) {
  return close_handle(actor, handle);
}

size_t Runtime::buffer_size(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return 0;
  auto* ref = r.buffer_ref(*d.value, handle);
  if (!ref || ref->owner != actor.task || (ref->cap_rights & rights::kRead) == 0) return 0;
  return ref->buffer->size;
}

}  // namespace idroid::exclave_rt
