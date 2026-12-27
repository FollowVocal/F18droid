// SPDX-License-Identifier: GPL-3.0-or-later
//
// Exclave software compatibility runtime (production source).
//
// This module is the shared implementation used by:
//   * the in-kernel trap 88 dispatcher (kernel/exclave_rt/trap88.cpp), and
//   * the host behaviour tests (tests/host/exclave_rt/).
//
// It models the *software* parts of an Exclave/Conclave system that can be
// verified on their own: isolation domains, execution tasks, Conclave
// lifecycle, a service registry, request/response endpoints, shared buffers
// and notifications.  It does not execute ExclaveCore code, does not emulate a
// secure coprocessor and does not claim hardware enclave guarantees; anything
// that needs a Conclave execution backend fails with Error::Unsupported.
#pragma once

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace idroid::exclave_rt {

struct Handle {
  uint64_t id{};
  uint64_t gen{};  // isolation-domain generation; a handle is only valid inside it
  bool operator==(const Handle&) const = default;
  explicit operator bool() const { return id != 0 && gen != 0; }
};

struct Actor {
  Handle domain;
  Handle task;
  bool operator==(const Actor&) const = default;
};

enum class Error : uint32_t {
  Ok = 0,
  InvalidArgument,
  PermissionDenied,
  NotFound,
  InvalidState,
  Exhausted,
  StaleHandle,
  Timeout,
  Closed,
  Exited,
  OutOfBounds,
  ReadOnly,
  Unsupported,
  Conflict,
  CrossDomain,
  Cancelled,
};
const char* error_name(Error e);

template <class T>
struct Result {
  Error error{Error::Ok};
  T value{};
  explicit operator bool() const { return error == Error::Ok; }
};

namespace rights {
constexpr uint32_t kNone = 0;
constexpr uint32_t kSend = 1u << 0;
constexpr uint32_t kRecv = 1u << 1;
constexpr uint32_t kManage = 1u << 2;
constexpr uint32_t kRead = 1u << 3;
constexpr uint32_t kWrite = 1u << 4;
constexpr uint32_t kSignal = 1u << 5;
constexpr uint32_t kWait = 1u << 6;
constexpr uint32_t kShare = 1u << 7;
constexpr uint32_t kAll = 0xffffffffu;
}  // namespace rights

using Bytes = std::vector<uint8_t>;

// Service handler. It runs without the runtime lock held. Returning Error::Ok
// fills reply; any other value is propagated to the caller's reply status.
using Handler = Error (*)(void* ctx, std::span<const uint8_t> request, Bytes& reply);

enum class ConclaveState { Created, Starting, Running, Stopping, Stopped, Failed };
enum class EndpointState { Open, Closed };

struct ConclaveInfo {
  Handle id;
  Handle owner;
  ConclaveState state{};
  Error last_error{};
  size_t services{};
};
struct ServiceInfo {
  Handle id;            // dynamic runtime handle of the registration
  Handle owner;
  Handle conclave;
  uint64_t resource_id{};  // exclaves SERVICE resource id (trap 88 r_id / endpoint_call id)
  size_t references{};
  size_t pending{};
  bool active{};
};
struct EndpointInfo {
  EndpointState state{};
  size_t pending{};
  bool service_active{};
};
struct Reply {
  Error status{Error::Ok};  // application status from the handler
  Bytes payload;
};
// Maximum value of a SERVICE resource id (osfmk/kern/exclaves_resource.h
// CONCLAVE_SERVICE_MAX = 192; valid resource ids are 0..191).
constexpr uint64_t kServiceResourceIdMax = 192;
struct Stats {
  uint64_t domains{}, tasks{}, conclaves{}, running_conclaves{};
  uint64_t services{}, active_services{}, service_refs{};
  uint64_t endpoints{}, open_endpoints{};
  uint64_t pending_calls{}, buffers{}, buffer_refs{}, notifications{}, waiters{};
  uint64_t calls{}, replies{}, timeouts{}, cancellations{}, revocations{};
  uint64_t objects_destroyed{};
};
struct Limits {
  size_t domains{64};
  size_t objects_per_domain{4096};
  size_t max_buffer_bytes{1u << 20};
  size_t max_call_payload{480};
  size_t max_reply_payload{480};
  size_t max_pending_per_service{64};
};

// Conclave execution backend. Return Error::Ok to allow the lifecycle
// transition. The production kernel installs no backend (there is no
// ExclaveCore execution environment), so starts fail with Error::Unsupported;
// tests install a software-only backend to exercise the rest of the runtime.
using Backend = Error (*)(void* ctx, Handle conclave, bool start);

class Runtime {
 public:
  explicit Runtime(Limits limits = {});
  ~Runtime();
  void set_conclave_backend(Backend backend, void* ctx);
  // True when a Conclave execution backend is installed. trap 88 launch uses
  // this to refuse without mutating the attached conclave's state.
  bool has_conclave_backend() const;
  Runtime(const Runtime&) = delete;
  Runtime& operator=(const Runtime&) = delete;

  // --- isolation domains and tasks -----------------------------------------
  Result<Handle> create_domain();
  Error destroy_domain(Handle domain);
  Result<Actor> create_task(Handle domain);
  Error exit_task(Actor actor);
  Stats stats() const;
  Result<Stats> stats(Handle domain) const;

  // --- capabilities ---------------------------------------------------------
  // Grants target_task (same domain) a new handle with a subset of the rights.
  Result<Handle> share(Actor owner, Handle handle, Handle target_task, uint32_t share_rights);
  // Revokes a handle owned by actor; the object is released when unreferenced.
  Error close_handle(Actor actor, Handle handle);

  // --- Conclave lifecycle ---------------------------------------------------
  Result<Handle> conclave_create(Actor actor);
  Error conclave_start(Actor actor, Handle conclave);
  Error conclave_stop(Actor actor, Handle conclave);
  Error conclave_destroy(Actor actor, Handle conclave);
  Result<ConclaveInfo> conclave_info(Actor actor, Handle conclave);

  // --- static resource table (model of xnuproxy's boot-time resource list) --
  // Production installs NO entries: the contents of the D93 xnuproxy table are
  // not known from local evidence, so none may be invented. Tests declare
  // their own non-production names ("test.*") to exercise the full
  // declaration -> task binding -> launch -> service ready -> lookup -> destroy
  // path. A static CONCLAVE resource is attached to a task by trap 88's
  // resolve_spawn_binding(); starting that conclave registers its declared
  // static services (resource ids < kServiceResourceIdMax).
  Result<uint64_t> declare_static_conclave(std::string_view name);
  Error declare_static_service(std::string_view conclave_name, std::string_view service_name,
                               Handler handler, void* ctx = nullptr);
  bool has_static_conclave(std::string_view name) const;
  // Creates a task-owned Conclave bound to a declared static resource.
  Result<Handle> conclave_create_from_static(Actor actor, std::string_view name);

  // --- service registry -----------------------------------------------------
  Result<Handle> service_register(Actor actor, Handle conclave, std::string_view name, Handler handler,
                                  void* ctx = nullptr);
  Result<Handle> service_lookup(Actor actor, std::string_view name, uint32_t lookup_rights = rights::kSend);
  Error service_unregister(Actor actor, Handle service_ref);
  Error service_release(Actor actor, Handle service_ref);
  Result<ServiceInfo> service_info(Actor actor, Handle service_ref);
  // Trap 88 lookup: find a registered service by name and return its resource
  // id (no lookup reference handle is created). Returns the first matching
  // service (active or not; check ServiceInfo::active).
  Result<ServiceInfo> service_find_by_name(Actor actor, std::string_view name) const;
  // Trap 88 lookup/endpoint_call: find an ACTIVE service of `conclave` by its
  // SERVICE resource id (< kServiceResourceIdMax).
  Result<ServiceInfo> service_find_by_resource_id(Actor actor, Handle conclave, uint64_t resource_id) const;
  // Trap 88 endpoint_call software transport: runs the service's handler
  // without the runtime lock. Fails with Error::Exited when the service was
  // revoked before or during the call.
  Result<Reply> service_dispatch(Actor actor, Handle conclave, uint64_t resource_id,
                                 std::span<const uint8_t> request);
  // Server side: dequeue and run one request (if any) before timeout. Returns
  // Error::Ok when one request was served (whatever the handler returned),
  // Error::Timeout when nothing arrived, Error::Exited when the service is gone.
  Error service_serve_one(Actor actor, Handle service_ref, std::chrono::milliseconds timeout);

  // --- endpoints -------------------------------------------------------------
  Result<Handle> endpoint_open(Actor actor, Handle service_ref, uint32_t endpoint_rights = rights::kSend);
  Result<Reply> endpoint_call(Actor actor, Handle endpoint, std::span<const uint8_t> request,
                              std::chrono::milliseconds timeout);
  Error endpoint_close(Actor actor, Handle endpoint);
  Result<EndpointInfo> endpoint_info(Actor actor, Handle endpoint);

  // --- buffers / shared memory ---------------------------------------------
  Result<Handle> buffer_create(Actor actor, size_t size, bool read_only = false);
  Error buffer_write(Actor actor, Handle buffer, size_t offset, std::span<const uint8_t> data);
  Result<Bytes> buffer_read(Actor actor, Handle buffer, size_t offset, size_t length);
  Error buffer_release(Actor actor, Handle buffer);
  size_t buffer_size(Actor actor, Handle buffer);

  // --- notifications ---------------------------------------------------------
  Result<Handle> notification_create(Actor actor, std::string_view name);
  Error notification_signal(Actor actor, Handle notification);
  // Waits until the sequence number differs from `observed` (set on entry when
  // null) or timeout/destroy. Returns the new sequence or an error.
  Result<uint64_t> notification_wait(Actor actor, Handle notification, uint64_t* observed,
                                     std::chrono::milliseconds timeout);
  uint64_t notification_sequence(Actor actor, Handle notification);
  Error notification_destroy(Actor actor, Handle notification);

 private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

}  // namespace idroid::exclave_rt