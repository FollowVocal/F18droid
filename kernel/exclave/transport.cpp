// SPDX-License-Identifier: GPL-3.0-or-later
#include "state.h"

#include <algorithm>
#include <string>

namespace exclave {
namespace {
constexpr uint32_t kMagic = 0x54535845; // EXST in little endian
constexpr uint16_t kVersion = 1;
constexpr size_t kHeader = 32;
using Clock = std::chrono::steady_clock;

template<class T> void put(Bytes& out, T value) {
  for (size_t i = 0; i < sizeof(T); ++i) out.push_back(static_cast<uint8_t>(value >> (8 * i)));
}
template<class T> T get(const Bytes& in, size_t offset) {
  uint64_t value = 0;
  for (size_t i = 0; i < sizeof(T); ++i) value |= uint64_t{in[offset + i]} << (8 * i);
  return static_cast<T>(value);
}
}
Result<Bytes> encode_message(const Message& m) {
  if (m.payload.size() > kMaxPayload) return {Error::MessageTooLarge};
  if (!m.id || static_cast<uint32_t>(m.status) > static_cast<uint32_t>(Error::Cancelled))
    return {Error::InvalidArgument};
  Bytes bytes;
  bytes.reserve(kHeader + m.payload.size());
  put(bytes, kMagic);
  put(bytes, kVersion);
  put(bytes, m.operation);
  put(bytes, static_cast<uint32_t>(m.payload.size()));
  put(bytes, static_cast<uint32_t>(m.status));
  put(bytes, m.id);
  put(bytes, m.response_to);
  bytes.insert(bytes.end(), m.payload.begin(), m.payload.end());
  return {Error::Ok, std::move(bytes)};
}
Result<Message> decode_message(const Bytes& wire) {
  if (wire.size() < kHeader) return {Error::InvalidArgument};
  if (wire.size() > kHeader + kMaxPayload) return {Error::MessageTooLarge};
  if (get<uint32_t>(wire, 0) != kMagic || get<uint16_t>(wire, 4) != kVersion)
    return {Error::ProtocolMismatch};
  auto size = get<uint32_t>(wire, 8);
  if (size > kMaxPayload) return {Error::MessageTooLarge};
  auto status = get<uint32_t>(wire, 12);
  auto id = get<uint64_t>(wire, 16);
  if (size != wire.size() - kHeader || status > static_cast<uint32_t>(Error::Cancelled) || !id)
    return {Error::InvalidArgument};
  return {Error::Ok, {id, get<uint64_t>(wire, 24), get<uint16_t>(wire, 6),
                      static_cast<Error>(status), Bytes(wire.begin() + kHeader, wire.end())}};
}
Result<Bytes> Runtime::send_wire(Actor actor, Handle endpoint_id, const Bytes& wire, QueryOptions options) {
  auto start_time = Clock::now();
  if (options.timeout.count() < 0 || options.dispatch_delay.count() < 0 ||
      options.timeout > std::chrono::hours(1) || options.dispatch_delay > std::chrono::hours(1))
    return {Error::InvalidArgument};
  auto request = decode_message(wire);
  if (!request) return {request.error};
  if (request.value.response_to || request.value.status != Error::Ok) return {Error::InvalidArgument};

  auto& r = *impl_;
  std::unique_lock lock(r.mutex);
  auto c = r.access(actor);
  if (!c) return {c.error};
  auto ep = r.endpoint(*c.value, actor, endpoint_id);
  if (!ep) return {ep.error};
  auto state = [&]() -> Error {
    auto current = r.access(actor);
    if (!current) return current.error;
    if (!ep.value->service->active) return Error::ServiceExited;
    switch (ep.value->state) {
      case EndpointState::Active: return Error::Ok;
      case EndpointState::Closed:
      case EndpointState::Closing: return Error::EndpointClosed;
      default: return Error::InvalidState;
    }
  };
  auto error = state();
  if (error != Error::Ok) return {error};
  if (c.value->pending >= r.limits.objects_per_context) return {Error::ResourceExhausted};
  auto deadline = start_time + options.timeout;
  auto dispatch_at = start_time + options.dispatch_delay;
  ++ep.value->pending;
  ++c.value->pending;
  while (Clock::now() < std::min(deadline, dispatch_at) && error == Error::Ok) {
    r.changed.wait_until(lock, std::min(deadline, dispatch_at));
    error = state();
  }
  --c.value->pending;
  if (--ep.value->pending == 0 && ep.value->state == EndpointState::Closing)
    ep.value->state = EndpointState::Closed;
  if (error != Error::Ok) return {error};
  if (Clock::now() >= deadline) return {Error::Timeout};

  // In-process synchronous fixture handler. Dispatch and revocation linearize under the state lock.
  auto id = r.allocate();
  if (!id) return {Error::ResourceExhausted};
  Message reply{id.id, request.value.id, request.value.operation, Error::Ok, {}};
  auto operation = static_cast<Operation>(request.value.operation);
  if ((operation == Operation::Ping || operation == Operation::GetRuntimeState) &&
      !request.value.payload.empty()) {
    reply.status = Error::InvalidArgument;
  } else {
    switch (operation) {
      case Operation::Ping:
        reply.payload = {'P', 'O', 'N', 'G'};
        break;
      case Operation::GetRuntimeState: {
        const auto& context = *c.value;
        const auto it = context.conclaves.find(ep.value->service->conclave.id);
        const bool started = it != context.conclaves.end() && it->second.state == ConclaveState::Started;
        std::string body = started ? "conclave=started" : "conclave=inactive";
        body += ";services=" + std::to_string(context.services.size()) +
            ";endpoints=" + std::to_string(context.endpoints.size()) +
            ";conclaves=" + std::to_string(context.conclaves.size());
        reply.payload.assign(body.begin(), body.end());
        break;
      }
      case Operation::Echo:
        reply.payload = std::move(request.value.payload);
        break;
      default: reply.status = Error::UnknownOperation; break;
    }
  }
  return encode_message(reply);
}

Result<Message> Runtime::send_query(Actor actor, Handle endpoint, Operation operation,
                                     Bytes payload, QueryOptions options) {
  Handle id;
  {
    std::lock_guard lock(impl_->mutex);
    id = impl_->allocate();
  }
  if (!id) return {Error::ResourceExhausted};
  Message message{id.id, 0, static_cast<uint16_t>(operation), Error::Ok, std::move(payload)};
  auto wire = encode_message(message);
  if (!wire) return {wire.error};
  auto reply = send_wire(actor, endpoint, wire.value, options);
  if (!reply) return {reply.error};
  auto decoded = decode_message(reply.value);
  if (!decoded) return decoded;
  if (decoded.value.response_to != message.id || decoded.value.operation != message.operation)
    return {Error::ProtocolMismatch};
  return decoded;
}

bool matches_historical_failure(const HistoricalFailure& record) {
  // Exact offline replay classifier. These legacy values are never fixture protocol statuses.
  return record.trap_status == 46 && record.tightbeam_error == 3 &&
         record.sil_status == 0xe00002bc && record.signal == 5;
}
} // namespace exclave
