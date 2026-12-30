// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace exclave {

struct Handle {
  uint64_t id{};
  uint64_t generation{};
  bool operator==(const Handle&) const = default;
  explicit operator bool() const { return id != 0 && generation != 0; }
};

struct Actor {
  Handle context;
  Handle task;
};

enum class Error : uint32_t {
  Ok, InvalidArgument, PermissionDenied, ServiceNotFound, ConclaveNotStarted,
  EndpointInvalid, EndpointClosed, Timeout, MessageTooLarge, ProtocolMismatch,
  ResourceExhausted, Conflict, InvalidState, StaleHandle, ContextClosed,
  ServiceExited, UnknownOperation, ReadOnly, OutOfBounds, Cancelled,
};

template<class T> struct Result {
  Error error{Error::Ok};
  T value{};
  explicit operator bool() const { return error == Error::Ok; }
};

enum class ConclaveState { Unbound, Created, Bound, Starting, Started, Stopping, Stopped, Released, Failed };
enum class EndpointState { Created, Bound, Active, Closing, Closed };
enum class ServiceType { Fixture };
enum class BufferType { Bytes, Words };
enum class Operation : uint16_t { Ping = 1, GetRuntimeState, Echo };

struct ConclaveInfo {
  Handle id;
  Handle context;
  Handle owner;
  ConclaveState state{};
  size_t references{};
  std::vector<Handle> resources;
  Error last_error{};
};
struct ServiceInfo {
  Handle id;
  Handle context;
  Handle conclave;
  ServiceType type{};
  size_t references{};
  bool active{};
};
struct EndpointInfo {
  EndpointState state{};
  Handle service;
  size_t references{};
};
struct Stats {
  size_t contexts{}, tasks{}, conclaves{}, services{}, service_refs{}, endpoints{};
  size_t buffers{}, buffer_refs{}, notifications{}, subscriptions{}, pending_queries{}, waiters{};
};
struct Limits {
  size_t contexts{64}, objects_per_context{1024}, max_buffer_bytes{65536};
};
struct QueryOptions {
  std::chrono::milliseconds timeout{1000};
  std::chrono::milliseconds dispatch_delay{0};
};
using Bytes = std::vector<uint8_t>;

struct Message {
  uint64_t id{};
  uint64_t response_to{};
  uint16_t operation{};
  Error status{};
  Bytes payload;
};

constexpr size_t kMaxPayload = 480;
Result<Bytes> encode_message(const Message& message);
Result<Message> decode_message(const Bytes& wire);

struct HistoricalFailure {
  int trap_status{};
  int tightbeam_error{};
  uint32_t sil_status{};
  int signal{};
};
bool matches_historical_failure(const HistoricalFailure& record);

} // namespace exclave
