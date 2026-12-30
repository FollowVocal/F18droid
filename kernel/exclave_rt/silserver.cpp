// SPDX-License-Identifier: GPL-3.0-or-later
#include "silserver.h"

#include <cmath>
#include <cstdio>
#include <cstring>
#include <optional>
#include <set>
#include <vector>

namespace idroid::exclave_rt {
namespace {

uint64_t load_le64(const uint8_t* p) {
  uint64_t v = 0;
  std::memcpy(&v, p, sizeof v);
  return v;
}
uint32_t load_le32(const uint8_t* p) {
  uint32_t v = 0;
  std::memcpy(&v, p, sizeof v);
  return v;
}
uint16_t load_le16(const uint8_t* p) {
  uint16_t v = 0;
  std::memcpy(&v, p, sizeof v);
  return v;
}
void store_le64(uint8_t* p, uint64_t v) { std::memcpy(p, &v, sizeof v); }
void store_le32(uint8_t* p, uint32_t v) { std::memcpy(p, &v, sizeof v); }

float load_f32(const uint8_t* p) {
  uint32_t b = load_le32(p);
  float f = 0.0f;
  std::memcpy(&f, &b, sizeof f);
  return f;
}
double load_f64(const uint8_t* p) {
  uint64_t b = load_le64(p);
  double d = 0.0;
  std::memcpy(&d, &b, sizeof d);
  return d;
}
void store_f32(uint8_t* p, float f) {
  uint32_t b = 0;
  std::memcpy(&b, &f, sizeof b);
  store_le32(p, b);
}

struct MethodSpec {
  SilMethod method;
  uint64_t selector;
  size_t body_bytes;  // exact encoded body length incl. 8-byte selector
  bool needs_renderer;
};

// Exact table from client wrappers (_silmanager_silmanager_* in OS .60
// SILManager.framework) cross-checked against ExclaveKit image 28 dispatcher
// 0x18172a20c and Swift Tightbeam Decoder calls [BINARY VERIFIED].
constexpr MethodSpec kMethodTable[] = {
    {SilMethod::kCreateRenderers, kSelCreateRenderers, 8, false},
    {SilMethod::kSetPower, kSelSetPower, 10, true},
    {SilMethod::kSwap, kSelSwap, 39, true},
    {SilMethod::kTurnOffIndicators, kSelTurnOffIndicators, 13, true},
    {SilMethod::kSwapEnd, kSelSwapEnd, 8, true},
    {SilMethod::kSoftBoundaryStrength, kSelSoftBoundaryStrength, 8, true},
    {SilMethod::kSetLogLevel, kSelSetLogLevel, 9, false},
};

const MethodSpec* find_spec(uint64_t selector) {
  for (const auto& s : kMethodTable) {
    if (s.selector == selector) return &s;
  }
  return nullptr;
}

// Decoded argument bundle (each field populated only for its method).
struct DecodedArgs {
  bool power_on{false};
  bool syncs{false};
  uint8_t log_level{0};
  uint8_t region{0};
  int32_t indicator{0};
  double pos_x{0};
  double pos_y{0};
  float z_rotation{0};
  uint16_t frame_number{0};
  float opacity{0};
  int32_t region_mask{0};
  bool synchronous{false};
};

// Returns Tightbeam error code or 0 when valid. Cursor bounds use limit = mrs*8
// exactly like _tb_message_precheck_decoding / Swift Tightbeam.Decoder.
uint32_t decode_method_args(const MethodSpec& spec, const uint8_t* body, size_t limit,
                            DecodedArgs& out) {
  // All methods already have limit >= spec.body_bytes checked by caller.
  auto need = [&](size_t cursor, size_t n) -> bool {
    return limit != 0 && cursor + n <= limit;
  };
  switch (spec.method) {
    case SilMethod::kSetPower: {
      if (!need(8, 2)) return kTbErrLengthMismatch;
      out.power_on = (body[8] & 1u) != 0;  // native decode_bool masks &1
      out.syncs = (body[9] & 1u) != 0;
      return 0;
    }
    case SilMethod::kSetLogLevel: {
      if (!need(8, 1)) return kTbErrLengthMismatch;
      out.log_level = body[8];
      return 0;
    }
    case SilMethod::kSwap: {
      if (!need(8, 1) || !need(9, 4) || !need(13, 8) || !need(21, 8) ||
          !need(29, 4) || !need(33, 2) || !need(35, 4)) {
        return kTbErrLengthMismatch;
      }
      out.region = body[8];
      out.indicator = static_cast<int32_t>(load_le32(body + 9));
      out.pos_x = load_f64(body + 13);
      out.pos_y = load_f64(body + 21);
      out.z_rotation = load_f32(body + 29);
      out.frame_number = load_le16(body + 33);
      out.opacity = load_f32(body + 35);
      if (out.indicator < 0 || !std::isfinite(out.pos_x) || !std::isfinite(out.pos_y) ||
          !std::isfinite(out.z_rotation) || !std::isfinite(out.opacity)) {
        return kTbErrInvalidParameter;
      }
      return 0;
    }
    case SilMethod::kTurnOffIndicators: {
      if (!need(8, 4) || !need(12, 1)) return kTbErrLengthMismatch;
      out.region_mask = static_cast<int32_t>(load_le32(body + 8));
      out.synchronous = (body[12] & 1u) != 0;
      if (out.region_mask < 0) return kTbErrInvalidParameter;
      return 0;
    }
    default:
      return 0;
  }
}

void hex_line(char* dst, size_t dst_cap, const char* tag, uint64_t seq, const char* kind, size_t off,
              std::span<const uint8_t> frame) {
  size_t j = static_cast<size_t>(std::snprintf(dst, dst_cap, "SILRPC %s #%llu %s +%03zu ", tag,
                                              static_cast<unsigned long long>(seq), kind, off));
  for (size_t i = 0; i < 64 && off + i < frame.size() && j + 3 < dst_cap; i++) {
    j += static_cast<size_t>(std::snprintf(dst + j, dst_cap - j, "%02x", frame[off + i]));
  }
}

}  // namespace

const char* sil_method_name(SilMethod m) {
  switch (m) {
    case SilMethod::kCreateRenderers: return "createRenderers";
    case SilMethod::kSetPower: return "setPower";
    case SilMethod::kSwap: return "swap";
    case SilMethod::kTurnOffIndicators: return "turnOffIndicators";
    case SilMethod::kSwapEnd: return "swapEnd";
    case SilMethod::kSoftBoundaryStrength: return "softBoundaryStrength";
    case SilMethod::kSetLogLevel: return "setLogLevel";
    case SilMethod::kUnknown: break;
  }
  return "unknown";
}

Bytes SilServer::encode_reply(std::span<const uint8_t> body, uint16_t flags_u16) {
  const size_t mrs = (body.size() + 7) >> 3;
  if (body.size() > kTbMaxBodyBytes || mrs == 0 || mrs > kTbMaxMrs) return {};
  Bytes out(kTbL4BufferSize, 0);
  const uint64_t mr0 = static_cast<uint64_t>(mrs) | (static_cast<uint64_t>(flags_u16) << 16);
  store_le64(out.data(), mr0);
  std::memcpy(out.data() + kTbL4BodyOffset, body.data(), body.size());
  // mr[63] (bytes 504..511) stays 0 [BINARY VERIFIED client check].
  return out;
}

Bytes SilServer::encode_u32_reply(uint32_t value) {
  uint8_t b[4];
  store_le32(b, value);
  return encode_reply(b, 0);
}

Bytes SilServer::encode_swap_reply(uint32_t error_code, uint64_t swap_id) {
  uint8_t b[12];  // packed on wire: u32 at body[0..3], u64 at body[4..11] (unaligned)
  store_le32(b, error_code);
  store_le64(b + 4, swap_id);
  return encode_reply(b, 0);
}

Bytes SilServer::encode_tb_error_reply(uint32_t tb_error_code) {
  uint8_t b[4];
  store_le32(b, tb_error_code);
  return encode_reply(b, kTbFlagError);
}

bool SilServer::decode_u32_reply(std::span<const uint8_t> frame, uint32_t& value,
                                 uint16_t& flags_u16) {
  if (frame.size() != kTbL4BufferSize) return false;
  if (load_le64(frame.data() + kTbStatusWordOffset) != 0) return false;
  const uint64_t mr0 = load_le64(frame.data());
  const size_t mrs = static_cast<size_t>(mr0 & kTbTagMrsMask);
  if (mrs == 0 || mrs > kTbMaxMrs || mrs * 8 < 4) return false;
  flags_u16 = static_cast<uint16_t>((mr0 >> 16) & 0xffffu);
  value = load_le32(frame.data() + kTbL4BodyOffset);
  return true;
}

bool SilServer::decode_swap_reply(std::span<const uint8_t> frame, uint32_t& error_code,
                                  uint64_t& swap_id, uint16_t& flags_u16) {
  if (frame.size() != kTbL4BufferSize) return false;
  if (load_le64(frame.data() + kTbStatusWordOffset) != 0) return false;
  const uint64_t mr0 = load_le64(frame.data());
  const size_t mrs = static_cast<size_t>(mr0 & kTbTagMrsMask);
  if (mrs == 0 || mrs > kTbMaxMrs || mrs * 8 < 12) return false;
  flags_u16 = static_cast<uint16_t>((mr0 >> 16) & 0xffffu);
  error_code = load_le32(frame.data() + kTbL4BodyOffset);
  swap_id = load_le64(frame.data() + kTbL4BodyOffset + 4);
  return true;
}

struct SilServer::Impl {
  explicit Impl(SilServerConfig c) : cfg(c) {}

  struct Renderer {
    uint32_t native_id{0};
    uint64_t object_handle{0};
    uint64_t generation{0};
    bool power_on{false};
    bool syncs{false};
    uint64_t power_transitions{0};
    float soft_boundary_strength{0.0f};
  };

  mutable std::mutex mu;
  SilServerConfig cfg;
  bool ready{true};
  bool revoked{false};
  bool running{true};
  uint64_t next_object_handle{0x100000000ULL};  // dynamic handle namespace, far from small r_ids
  uint64_t next_generation{1};
  uint64_t next_call_seq{1};
  std::optional<Renderer> renderer;
  uint8_t log_level{0};
  SilServerStats st;
  uint64_t in_flight{0};
  std::map<uint64_t, uint32_t> full_dump_budget;  // per method selector -> remaining dumps
  std::map<uint64_t, uint64_t> method_calls;
  std::set<uint64_t> exited_sessions;

  void emit_log(const std::string& line) {
    if (cfg.log) cfg.log(cfg.log_ctx, line.c_str());
  }
};

SilServer::SilServer(SilServerConfig cfg) : impl_(std::make_unique<Impl>(cfg)) {}
SilServer::~SilServer() = default;

Error SilServer::trap_handler(void* ctx, std::span<const uint8_t> request, Bytes& reply) {
  auto* self = static_cast<SilServer*>(ctx);
  if (!self) return Error::InvalidArgument;
  return self->handle(request, reply);
}

Error SilServer::handle(std::span<const uint8_t> request, Bytes& reply, const CallContext& ctx) {
  reply.clear();
  struct FlightScope {
    SilServer::Impl& impl;
    explicit FlightScope(SilServer::Impl& i) : impl(i) {
      std::lock_guard lk(impl.mu);
      impl.in_flight++;
      if (impl.in_flight > impl.st.peak_in_flight) impl.st.peak_in_flight = impl.in_flight;
    }
    ~FlightScope() {
      std::lock_guard lk(impl.mu);
      impl.in_flight--;
    }
  } flight(*impl_);

  if (request.size() != kTbL4BufferSize) {
    std::lock_guard lk(impl_->mu);
    impl_->st.calls++;
    impl_->st.bad_frame++;
    return Error::InvalidArgument;
  }

  // --- Phase 1: parse L4 tag + Tightbeam selector/args (lock-free local read) ---
  const uint64_t mr0 = load_le64(request.data());
  const size_t mrs = static_cast<size_t>(mr0 & kTbTagMrsMask);
  const uint16_t req_flags = static_cast<uint16_t>((mr0 >> 16) & 0xffffu);
  const size_t limit = mrs * 8;  // decode limit used by precheck_decoding
  const uint8_t* body = request.data() + kTbL4BodyOffset;

  {
    std::lock_guard lk(impl_->mu);
    impl_->st.calls++;
    impl_->st.last_method = SilMethod::kUnknown;
  }

  if (mrs == 0 || mrs > kTbMaxMrs || limit > kTbMaxBodyBytes || (req_flags & kTbFlagError) != 0) {
    std::lock_guard lk(impl_->mu);
    impl_->st.bad_frame++;
    impl_->st.last_tb_error = kTbErrMalformedFrame;
    reply = encode_tb_error_reply(kTbErrMalformedFrame);
    impl_->emit_log("TIGHTBEAM error_reply reason=malformed_l4_tag");
    return Error::Ok;
  }
  if (limit < 8) {
    std::lock_guard lk(impl_->mu);
    impl_->st.bad_length++;
    impl_->st.last_tb_error = kTbErrLengthMismatch;
    reply = encode_tb_error_reply(kTbErrLengthMismatch);
    impl_->emit_log("TIGHTBEAM error_reply reason=body_shorter_than_selector");
    return Error::Ok;
  }
  const uint64_t selector = load_le64(body);
  const MethodSpec* spec = find_spec(selector);
  if (!spec) {
    std::lock_guard lk(impl_->mu);
    impl_->st.unknown_selector++;
    impl_->st.last_tb_error = kTbErrUnknownSelector;
    char msg[160];
    std::snprintf(msg, sizeof msg, "TIGHTBEAM error_reply reason=unknown_selector sel=0x%016llx",
                  static_cast<unsigned long long>(selector));
    impl_->emit_log(msg);
    reply = encode_tb_error_reply(kTbErrUnknownSelector);
    return Error::Ok;
  }

  {
    std::lock_guard lk(impl_->mu);
    impl_->st.last_method = spec->method;
    impl_->st.parse_ok++;
  }

  if (limit < spec->body_bytes) {
    std::lock_guard lk(impl_->mu);
    impl_->st.bad_length++;
    impl_->st.last_tb_error = kTbErrLengthMismatch;
    reply = encode_tb_error_reply(kTbErrLengthMismatch);
    impl_->emit_log(std::string("TIGHTBEAM error_reply reason=length_mismatch method=") +
                    sil_method_name(spec->method) + " mrs=" + std::to_string(mrs) +
                    " need_body=" + std::to_string(spec->body_bytes));
    return Error::Ok;
  }

  DecodedArgs args{};
  const uint32_t arg_err = decode_method_args(*spec, body, limit, args);
  if (arg_err != 0) {
    std::lock_guard lk(impl_->mu);
    impl_->st.invalid_param++;
    impl_->st.last_tb_error = arg_err;
    reply = encode_tb_error_reply(arg_err);
    impl_->emit_log(std::string("TIGHTBEAM error_reply reason=invalid_parameter method=") +
                    sil_method_name(spec->method));
    return Error::Ok;
  }

  // --- Phase 2: pre-hook lifecycle checks ---
  {
    std::lock_guard lk(impl_->mu);
    if (!impl_->running) return Error::Closed;
    if (impl_->revoked) {
      impl_->st.rejected_revoked++;
      return Error::Exited;
    }
    if (ctx.deadline != std::chrono::steady_clock::time_point{} &&
        std::chrono::steady_clock::now() >= ctx.deadline) {
      impl_->st.timeouts++;
      return Error::Timeout;
    }
    if ((ctx.cancelled && ctx.cancelled->load()) || impl_->exited_sessions.contains(ctx.session_id)) {
      impl_->st.cancelled++;
      return Error::Cancelled;
    }
  }

  // Optional pre-commit observation hook (called WITHOUT holding mu so hooks
  // and concurrent threads may call lifecycle methods without deadlock).
  if (impl_->cfg.pre_commit_hook) {
    impl_->cfg.pre_commit_hook(impl_->cfg.hook_ctx, spec->method, ctx.session_id);
  }

  // --- Phase 3: commit business execution atomically under lock ---
  Bytes out_reply;
  std::string summary;
  bool log_full = false;
  uint64_t call_seq = 0;
  {
    std::lock_guard lk(impl_->mu);
    if (!impl_->running) return Error::Closed;
    if (impl_->revoked) {
      impl_->st.rejected_revoked++;
      return Error::Exited;
    }
    if (ctx.deadline != std::chrono::steady_clock::time_point{} &&
        std::chrono::steady_clock::now() >= ctx.deadline) {
      impl_->st.timeouts++;
      return Error::Timeout;
    }
    if ((ctx.cancelled && ctx.cancelled->load()) || impl_->exited_sessions.contains(ctx.session_id)) {
      impl_->st.cancelled++;
      return Error::Cancelled;
    }
    if (!impl_->ready) {
      impl_->st.rejected_not_ready++;
      impl_->st.last_tb_error = kTbErrServiceNotReady;
      out_reply = encode_tb_error_reply(kTbErrServiceNotReady);
      summary = "TIGHTBEAM error_reply reason=service_not_ready method=" +
                std::string(sil_method_name(spec->method));
    } else {
      call_seq = impl_->next_call_seq++;
      const uint64_t mc = ++impl_->method_calls[selector];
      log_full = (mc <= 4);  // full 512B raw hex logged for first 4 calls per method

      switch (spec->method) {
        case SilMethod::kCreateRenderers: {
          if (!impl_->renderer.has_value()) {
            Impl::Renderer r;
            r.native_id = 0;  // native SILRenderer.get(id: 0) / init(id: 0) [BINARY VERIFIED]
            r.object_handle = impl_->next_object_handle++;
            r.generation = impl_->next_generation++;
            impl_->renderer = r;
            impl_->st.renderer_creates++;
          } else {
            impl_->st.renderer_reuses++;
          }
          out_reply = encode_u32_reply(kSilStatusOk);
          char b[220];
          std::snprintf(b, sizeof b,
                        "SILRPC ok method=createRenderers selector=0x%016llx mrs=%zu status=0 obj=0x%llx "
                        "gen=%llu creates=%llu reuses=%llu (software renderer, no hw SIL claim)",
                        static_cast<unsigned long long>(selector), mrs,
                        static_cast<unsigned long long>(impl_->renderer->object_handle),
                        static_cast<unsigned long long>(impl_->renderer->generation),
                        static_cast<unsigned long long>(impl_->st.renderer_creates),
                        static_cast<unsigned long long>(impl_->st.renderer_reuses));
          summary = b;
          impl_->st.success_replies++;
          break;
        }
        case SilMethod::kSetLogLevel: {
          impl_->log_level = args.log_level;
          out_reply = encode_u32_reply(kSilStatusOk);
          impl_->st.success_replies++;
          char b[200];
          std::snprintf(b, sizeof b, "SILRPC ok method=setLogLevel level=%u status=0",
                        static_cast<unsigned>(impl_->log_level));
          summary = b;
          break;
        }
        case SilMethod::kSetPower: {
          if (!impl_->renderer.has_value()) {
            impl_->st.renderer_not_created++;
            impl_->st.last_tb_error = kTbErrRendererNotCreated;
            out_reply = encode_tb_error_reply(kTbErrRendererNotCreated);
            summary = "TIGHTBEAM error_reply reason=renderer_not_created method=setPower";
          } else {
            impl_->renderer->power_on = args.power_on;
            impl_->renderer->syncs = args.syncs;
            impl_->renderer->power_transitions++;
            out_reply = encode_u32_reply(kSilStatusOk);
            impl_->st.success_replies++;
            char b[220];
            std::snprintf(b, sizeof b,
                          "SILRPC ok method=setPower power=%d syncs=%d status=0 transitions=%llu "
                          "(software power state only)",
                          args.power_on ? 1 : 0, args.syncs ? 1 : 0,
                          static_cast<unsigned long long>(impl_->renderer->power_transitions));
            summary = b;
          }
          break;
        }
        case SilMethod::kSoftBoundaryStrength: {
          if (!impl_->renderer.has_value()) {
            impl_->st.renderer_not_created++;
            impl_->st.last_tb_error = kTbErrRendererNotCreated;
            out_reply = encode_tb_error_reply(kTbErrRendererNotCreated);
            summary = "TIGHTBEAM error_reply reason=renderer_not_created method=softBoundaryStrength";
          } else {
            uint8_t b4[4];
            store_f32(b4, impl_->renderer->soft_boundary_strength);
            out_reply = encode_reply(b4, 0);
            impl_->st.success_replies++;
            char b[200];
            std::snprintf(b, sizeof b, "SILRPC ok method=softBoundaryStrength f32=%.6f (software renderer state)",
                          static_cast<double>(impl_->renderer->soft_boundary_strength));
            summary = b;
          }
          break;
        }
        case SilMethod::kSwap:
        case SilMethod::kTurnOffIndicators: {
          const char* mname = sil_method_name(spec->method);
          if (!impl_->renderer.has_value()) {
            impl_->st.renderer_not_created++;
            impl_->st.last_tb_error = kTbErrRendererNotCreated;
            out_reply = encode_tb_error_reply(kTbErrRendererNotCreated);
            summary = std::string("TIGHTBEAM error_reply reason=renderer_not_created method=") + mname;
          } else if (!impl_->cfg.secure_display_pipe_present) {
            // Honest capability refusal in native SwapReturn.error slot: non-zero
            // error code, swapID = 0 (no fabricated swap ID, no fake secure swap).
            out_reply = encode_swap_reply(kSilStatusCapabilityRefused, 0);
            impl_->st.capability_refusals++;
            char b[240];
            std::snprintf(b, sizeof b,
                          "SILRPC business_refused method=%s SwapReturn.error=0x%x swapID=0 "
                          "(no secure display pipe backend)",
                          mname, kSilStatusCapabilityRefused);
            summary = b;
          } else {
            // No Exclave display backend is ever attached on this platform;
            // even if misconfigured, never fabricate a successful secure swap.
            out_reply = encode_swap_reply(kSilStatusInvalidState, 0);
            impl_->st.capability_refusals++;
            char b[240];
            std::snprintf(b, sizeof b, "SILRPC business_refused method=%s reason=display_backend_unimplemented error=0x%x",
                          mname, kSilStatusInvalidState);
            summary = b;
          }
          break;
        }
        case SilMethod::kSwapEnd: {
          if (!impl_->renderer.has_value()) {
            impl_->st.renderer_not_created++;
            impl_->st.last_tb_error = kTbErrRendererNotCreated;
            out_reply = encode_tb_error_reply(kTbErrRendererNotCreated);
            summary = "TIGHTBEAM error_reply reason=renderer_not_created method=swapEnd";
          } else if (!impl_->cfg.secure_display_pipe_present) {
            out_reply = encode_u32_reply(kSilStatusCapabilityRefused);
            impl_->st.capability_refusals++;
            summary = "SILRPC business_refused method=swapEnd status=0x53494c01 (no secure display pipe)";
          } else {
            out_reply = encode_u32_reply(kSilStatusInvalidState);
            impl_->st.capability_refusals++;
            summary = "SILRPC business_refused method=swapEnd reason=display_backend_unimplemented";
          }
          break;
        }
        case SilMethod::kUnknown:
          out_reply = encode_tb_error_reply(kTbErrUnknownSelector);
          impl_->st.tb_error_replies++;
          summary = "TIGHTBEAM error_reply reason=unknown";
          break;
      }
    }
  }

  reply = out_reply;
  impl_->emit_log(summary);
  if (log_full) {
    // Emit complete 512B raw request and response hex in 64-byte chunks so every
    // line stays well below the 256-byte kernel log buffer. Enables exact offline
    // reconstruction of raw wire bytes from device logs.
    char line[224];
    for (size_t off = 0; off < kTbL4BufferSize; off += 64) {
      hex_line(line, sizeof line, "raw", call_seq, "REQ", off, request);
      impl_->emit_log(line);
      hex_line(line, sizeof line, "raw", call_seq, "RSP", off, reply);
      impl_->emit_log(line);
    }
  }
  return Error::Ok;
}

void SilServer::set_ready(bool ready) {
  std::lock_guard lk(impl_->mu);
  impl_->ready = ready;
}
bool SilServer::ready() const {
  std::lock_guard lk(impl_->mu);
  return impl_->ready;
}
void SilServer::revoke() {
  std::lock_guard lk(impl_->mu);
  impl_->revoked = true;
  if (impl_->renderer.has_value()) {
    impl_->renderer.reset();
    impl_->st.renderer_releases++;
  }
}
bool SilServer::revoked() const {
  std::lock_guard lk(impl_->mu);
  return impl_->revoked;
}
void SilServer::server_shutdown() {
  std::lock_guard lk(impl_->mu);
  if (impl_->running) impl_->st.server_shutdowns++;
  impl_->running = false;
  if (impl_->renderer.has_value()) {
    impl_->renderer.reset();
    impl_->st.renderer_releases++;
  }
}
Error SilServer::release_renderer() {
  std::lock_guard lk(impl_->mu);
  if (!impl_->renderer.has_value()) return Error::NotFound;
  impl_->renderer.reset();
  impl_->st.renderer_releases++;
  return Error::Ok;
}
void SilServer::on_client_exit(uint64_t session_id) {
  std::lock_guard lk(impl_->mu);
  impl_->exited_sessions.insert(session_id);
  if (impl_->exited_sessions.size() > 4096) impl_->exited_sessions.erase(impl_->exited_sessions.begin());
  impl_->st.client_exits++;
}
bool SilServer::validate_renderer_handle(uint64_t object_handle) const {
  std::lock_guard lk(impl_->mu);
  return impl_->renderer.has_value() && object_handle != 0 &&
         impl_->renderer->object_handle == object_handle;
}
RendererSnapshot SilServer::renderer_snapshot() const {
  std::lock_guard lk(impl_->mu);
  RendererSnapshot s;
  if (impl_->renderer.has_value()) {
    s.present = true;
    s.native_id = impl_->renderer->native_id;
    s.object_handle = impl_->renderer->object_handle;
    s.generation = impl_->renderer->generation;
    s.power_on = impl_->renderer->power_on;
    s.syncs = impl_->renderer->syncs;
    s.power_transitions = impl_->renderer->power_transitions;
  }
  return s;
}
SilServerStats SilServer::stats() const {
  std::lock_guard lk(impl_->mu);
  return impl_->st;
}
uint8_t SilServer::log_level() const {
  std::lock_guard lk(impl_->mu);
  return impl_->log_level;
}

}  // namespace idroid::exclave_rt
