// SPDX-License-Identifier: GPL-3.0-or-later
//
// SILManager Tightbeam software-compatible server (production source).
//
// Shared by the in-kernel trap 88 endpoint_call handler (kernel_glue.cpp) and
// the host behaviour tests (tests/host/exclave_rt/silserver_test.cpp). This
// translation unit deliberately has NO kernel header dependencies (no log.h /
// trap.h) so host tests exercise the exact same code that ships in libikernel.so.
//
// Wire protocol [BINARY VERIFIED] against OS .62 Tightbeam (client) and
// ExclaveKit cache image 28 SILManagerComponent + image 74 Tightbeam (server):
//   * L4 IPC buffer is 512 bytes. mr[0] (bytes 0..7, u64 LE) is the tag:
//     mrs = tag & 0x3f, flags_u16 = (tag >> 16) & 0xffff. Body starts at byte 16
//     (mr[2]); mr[63] (bytes 504..511) is 0 on replies.
//   * Tightbeam body begins with u64 method selector at body cursor 0
//     (buffer bytes 16..23 = mr[2]). Arguments follow packed with NO alignment
//     padding at body cursor 8. mrs = (payload_bytes + 7) >> 3, so the decode
//     limit seen by precheck_decoding is mrs*8 (<= 0x1b0 = 432).
//   * Client accept chain [BINARY VERIFIED]:
//       kr == 0 (trap 88), reply mr[63] == 0, (reply mr[0] & 0x3f)*8 <= 0x1b0.
//     Then _tb_connection_send_query returns 4 if flags_u16 bit 3 (0x8) is set,
//     else returns 0 (with flags_u16 == 0 and options == 2). The generated
//     wrapper then decodes the return value from body cursor 0 (buffer+16).
//
// Capability boundary (explicit, never faked):
//   There is no ExclaveCore / ExclaveKit hardware execution environment, SPTM,
//   SEP, or secure display-pipe swap backend on this platform. createRenderers
//   creates and manages a real *software* Renderer state object (native
//   SILRenderer id is 0) with object handle/generation, lifecycle and power/log
//   state; setLogLevel / setPower / softBoundaryStrength operate on that real
//   software state. Secure indicator display swaps (swap / turnOffIndicators /
//   swapEnd) require the secure display pipe: when no secure display backend is
//   attached they honestly return SwapReturn{error != 0, swapID == 0} or a
//   non-zero UInt32 status instead of fabricating a successful secure swap.
#pragma once

#include "runtime.h"

#include <atomic>
#include <chrono>
#include <cstdint>
#include <map>
#include <mutex>
#include <span>
#include <string>

namespace idroid::exclave_rt {

constexpr size_t kTbL4BufferSize = 0x200;      // 512 bytes
constexpr size_t kTbL4BodyOffset = 16;         // mr[2]
constexpr size_t kTbStatusWordOffset = 504;    // mr[63]
constexpr size_t kTbMaxBodyBytes = 0x1b0;      // 432 bytes (native client limit)
constexpr size_t kTbMaxMrs = kTbMaxBodyBytes / 8;  // 54
constexpr uint64_t kTbTagMrsMask = 0x3f;
constexpr uint16_t kTbFlagError = 0x8;         // flags_u16 bit 3

// Binary-verified u64 method selectors (first 8 bytes of Tightbeam body).
constexpr uint64_t kSelCreateRenderers = 0x74e2ed7425cd826aULL;
constexpr uint64_t kSelSetPower = 0xa410c7076a35a6e8ULL;
constexpr uint64_t kSelSwap = 0xa1b06acb080733f6ULL;
constexpr uint64_t kSelTurnOffIndicators = 0x67c81ed3212cd499ULL;
constexpr uint64_t kSelSwapEnd = 0x7c740f6e7438c1baULL;  // native swapEnds, client swapEnd
constexpr uint64_t kSelSoftBoundaryStrength = 0xad54c35aa7a54d41ULL;
constexpr uint64_t kSelSetLogLevel = 0x8fcdc6e3802c9b2cULL;

enum class SilMethod : uint32_t {
  kUnknown = 0,
  kCreateRenderers,
  kSetPower,
  kSwap,
  kTurnOffIndicators,
  kSwapEnd,
  kSoftBoundaryStrength,
  kSetLogLevel,
};
const char* sil_method_name(SilMethod m);

// Business status values in UInt32 / SwapReturn.error return slots.
// Native success value is 0 [BINARY VERIFIED]. Non-zero values below are
// explicitly compat-defined refusal codes (never claimed to be native SILError
// hash codes, which are String-hash derived at runtime).
constexpr uint32_t kSilStatusOk = 0;
constexpr uint32_t kSilStatusCapabilityRefused = 0x53494c01u;  // 'SIL' + 0x01
constexpr uint32_t kSilStatusInvalidState = 0x53494c02u;       // 'SIL' + 0x02

// Tightbeam-level error codes encoded at body[0..3] of an error-flag reply.
// (Client stops at send_query with error 4 when flags & 0x8, before decoding
// the body; the u32 is recorded for diagnostics and host tests.)
constexpr uint32_t kTbErrMalformedFrame = 1;
constexpr uint32_t kTbErrUnknownSelector = 2;
constexpr uint32_t kTbErrLengthMismatch = 3;
constexpr uint32_t kTbErrInvalidParameter = 4;
constexpr uint32_t kTbErrServiceNotReady = 5;
constexpr uint32_t kTbErrRendererNotCreated = 6;
constexpr uint32_t kTbErrRequestCancelled = 7;

using SilLogFn = void (*)(void* log_ctx, const char* msg);

struct SilServerConfig {
  bool exclaves_core_present{false};          // always false on this platform
  bool secure_display_pipe_present{false};    // false unless real backend attached
  SilLogFn log{nullptr};
  void* log_ctx{nullptr};
  // Test/diagnostic hook to observe entry into business execution while still
  // running the real production state machine (default nullptr).
  void (*pre_commit_hook)(void* hook_ctx, SilMethod method, uint64_t session_id) = nullptr;
  void* hook_ctx{nullptr};
};

struct CallContext {
  uint64_t session_id{1};  // software caller session id (not a Conclave handle)
  std::chrono::steady_clock::time_point deadline{};  // default = no deadline
  std::atomic<bool>* cancelled{nullptr};             // optional external cancel flag
};

struct RendererSnapshot {
  bool present{false};
  uint32_t native_id{0};         // native SILRenderer id 0
  uint64_t object_handle{0};     // dynamic object handle, distinct from resource id
  uint64_t generation{0};        // renderer instance generation (stale handles fail)
  bool power_on{false};
  bool syncs{false};
  uint64_t power_transitions{0};
};

struct SilServerStats {
  uint64_t calls{0};
  uint64_t parse_ok{0};
  uint64_t bad_frame{0};
  uint64_t unknown_selector{0};
  uint64_t bad_length{0};
  uint64_t invalid_param{0};
  uint64_t rejected_not_ready{0};
  uint64_t rejected_revoked{0};
  uint64_t renderer_not_created{0};
  uint64_t success_replies{0};
  uint64_t tb_error_replies{0};
  uint64_t capability_refusals{0};
  uint64_t renderer_creates{0};
  uint64_t renderer_reuses{0};
  uint64_t renderer_releases{0};
  uint64_t client_exits{0};
  uint64_t timeouts{0};
  uint64_t cancelled{0};
  uint64_t server_shutdowns{0};
  uint64_t peak_in_flight{0};
  SilMethod last_method{SilMethod::kUnknown};
  uint32_t last_tb_error{0};
};

class SilServer {
 public:
  explicit SilServer(SilServerConfig cfg = {});
  ~SilServer();

  // Core Tightbeam request/reply handler.
  //  - Returns Error::Ok with a 512-byte reply frame in `reply` for successful
  //    calls, capability-refused business results, and Tightbeam protocol error
  //    frames (mr[0] flags bit 3 set).
  //  - Returns a non-Ok Error (and leaves `reply` empty) for transport/lifecycle
  //    failures where no Tightbeam reply is delivered: request size != 512
  //    (Error::InvalidArgument), service revoked (Error::Exited), server
  //    shutdown (Error::Closed), deadline expired (Error::Timeout), or caller
  //    cancelled / exited mid-call (Error::Cancelled).
  Error handle(std::span<const uint8_t> request, Bytes& reply, const CallContext& ctx = {});

  // Handler entry point compatible with Runtime::declare_static_service.
  static Error trap_handler(void* ctx, std::span<const uint8_t> request, Bytes& reply);

  // Tightbeam L4 reply encoder/decoder helpers (production format logic, also
  // exercised directly by host tests).
  static Bytes encode_reply(std::span<const uint8_t> body, uint16_t flags_u16 = 0);
  static Bytes encode_u32_reply(uint32_t value);
  static Bytes encode_swap_reply(uint32_t error_code, uint64_t swap_id);
  static Bytes encode_tb_error_reply(uint32_t tb_error_code);
  static bool decode_u32_reply(std::span<const uint8_t> frame, uint32_t& value, uint16_t& flags_u16);
  static bool decode_swap_reply(std::span<const uint8_t> frame, uint32_t& error_code,
                                uint64_t& swap_id, uint16_t& flags_u16);

  // Lifecycle and state inspection.
  void set_ready(bool ready);
  bool ready() const;
  void revoke();
  bool revoked() const;
  void server_shutdown();
  Error release_renderer();
  void on_client_exit(uint64_t session_id);
  bool validate_renderer_handle(uint64_t object_handle) const;

  RendererSnapshot renderer_snapshot() const;
  SilServerStats stats() const;
  uint8_t log_level() const;

 private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

}  // namespace idroid::exclave_rt
