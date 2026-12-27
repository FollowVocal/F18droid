// SPDX-License-Identifier: GPL-3.0-or-later
#include "internal.h"

namespace idroid::exclave_rt {

Result<Handle> Runtime::endpoint_open(Actor actor, Handle service_ref, uint32_t endpoint_rights) {
  const uint32_t cap = endpoint_rights & (rights::kSend | rights::kManage | rights::kShare);
  if (cap == rights::kNone) return {Error::InvalidArgument};
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto& dom = *d.value;
  auto ref = r.resolve_service(dom, service_ref, actor.task, rights::kSend | cap);
  if (!ref) return {ref.error == Error::PermissionDenied ? Error::PermissionDenied : ref.error};
  if (!ref.value->active) return {Error::Exited};
  auto id = r.next_id(dom);
  if (!id) return {Error::Exhausted};
  auto ep = std::make_shared<Endpoint>();
  ep->owner = actor.task;
  ep->service = ref.value;
  ep->cap_rights = cap;
  dom.endpoints.emplace(id.id, ep);
  return {Error::Ok, id};
}

Result<Reply> Runtime::endpoint_call(Actor actor, Handle handle, std::span<const uint8_t> request,
                                     std::chrono::milliseconds timeout) {
  auto& r = *impl_;
  if (request.size() > r.limits.max_call_payload) return {Error::InvalidArgument};
  std::shared_ptr<Endpoint> ep;
  std::shared_ptr<Service> svc;
  auto p = std::make_shared<Pending>();
  {
    std::unique_lock lock(r.mu);
    auto d = r.access(actor);
    if (!d) return {d.error};
    ep = r.endpoint(*d.value, handle);
    if (!ep) return {Error::StaleHandle};
    if (ep->owner != actor.task) return {Error::PermissionDenied};
    if ((ep->cap_rights & rights::kSend) == 0) return {Error::PermissionDenied};
    svc = ep->service;
    if (ep->state != EndpointState::Open || !svc->active) return {Error::Exited};
    if (svc->pending >= r.limits.max_pending_per_service) return {Error::Exhausted};
    p->service = svc;
    p->endpoint = ep;
    p->request.assign(request.begin(), request.end());
    svc->queue.push_back(p);
    svc->pending++;
    ep->pending++;
    r.counters.calls++;
    // Wake a server thread already blocked in service_serve_one: without this
    // a caller that arrives after the server started waiting deadlocks until
    // the timeout (found by the TSan host build, FIX-08.18 R3).
    r.cv.notify_all();
    auto done = [&p] { return p->done; };
    if (timeout.count() < 0) {
      r.cv.wait(lock, done);
    } else if (!r.cv.wait_for(lock, timeout, done)) {
      p->transport = Error::Timeout;
      p->done = true;
      p->abandoned = true;
      r.complete_locked(p);
      r.counters.timeouts++;
    }
  }
  if (p->transport != Error::Ok) return {p->transport};
  return {Error::Ok, Reply{p->status, std::move(p->reply)}};
}

Error Runtime::endpoint_close(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return d.error;
  auto& dom = *d.value;
  auto ep = r.endpoint(dom, handle);
  if (!ep) return Error::StaleHandle;
  if (ep->owner != actor.task) return Error::PermissionDenied;
  ep->state = EndpointState::Closed;
  // Requests this endpoint still has queued or in flight are failed to their
  // callers with Error::Closed instead of hanging until timeout.
  for (auto& [id, svc] : dom.services) {
    for (auto it = svc->queue.begin(); it != svc->queue.end();) {
      auto& q = *it;
      if (q->endpoint.lock() == ep && !q->done) {
        q->transport = Error::Closed;
        q->done = true;
        q->abandoned = true;
        r.complete_locked(q);
        r.counters.cancellations++;
      }
      ++it;
    }
    std::erase_if(svc->queue, [](const std::shared_ptr<Pending>& q) { return q->abandoned || q->done; });
  }
  r.cv.notify_all();
  return Error::Ok;
}

Result<EndpointInfo> Runtime::endpoint_info(Actor actor, Handle handle) {
  auto& r = *impl_;
  std::lock_guard lock(r.mu);
  auto d = r.access(actor);
  if (!d) return {d.error};
  auto ep = r.endpoint(*d.value, handle);
  if (!ep) return {Error::StaleHandle};
  if (ep->owner != actor.task) return {Error::PermissionDenied};
  return {Error::Ok, EndpointInfo{ep->state, ep->pending, ep->service->active}};
}

Error Runtime::service_serve_one(Actor actor, Handle service_ref, std::chrono::milliseconds timeout) {
  auto& r = *impl_;
  std::shared_ptr<Service> svc;
  std::shared_ptr<Pending> job;
  {
    std::unique_lock lock(r.mu);
    auto d = r.access(actor);
    if (!d) return d.error;
    auto ref = r.resolve_service(*d.value, service_ref, actor.task, rights::kRecv | rights::kManage);
    if (!ref) return ref.error;
    svc = ref.value;
    auto ready = [&] { return !svc->active || !svc->queue.empty(); };
    if (timeout.count() < 0) {
      r.cv.wait(lock, ready);
    } else if (!r.cv.wait_for(lock, timeout, ready)) {
      return Error::Timeout;
    }
    if (!svc->active) return Error::Exited;
    while (!svc->queue.empty()) {
      auto cand = svc->queue.front();
      svc->queue.pop_front();
      if (!cand->abandoned && !cand->done) {
        job = cand;
        break;
      }
    }
    if (!job) return Error::Timeout;  // only abandoned requests were queued
  }
  // Handlers execute without the runtime lock; a concurrent revoke or an
  // endpoint close is observed again before the reply is published.
  Bytes reply;
  Error status = svc->handler(svc->handler_ctx, job->request, reply);
  if (status == Error::Ok && reply.size() > r.limits.max_reply_payload) status = Error::InvalidArgument;
  {
    std::lock_guard lock(r.mu);
    if (!job->abandoned && !job->done) {
      job->status = status;
      job->reply = std::move(reply);
      job->done = true;
      r.counters.replies++;
    }
    r.complete_locked(job);
    r.cv.notify_all();
  }
  return Error::Ok;
}

}  // namespace idroid::exclave_rt
