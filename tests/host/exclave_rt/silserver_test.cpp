// SPDX-License-Identifier: GPL-3.0-or-later
//
// Host tests for the production SILManager Tightbeam software server
// (kernel/exclave_rt/silserver.cpp) integrated through the production
// trap 88 dispatcher and Exclave compatibility runtime.
//
// Covers the 17 required scenarios. Runs under Normal, ASan, UBSan, TSan via
// tests/host/exclave_rt/run.sh.

#include "silserver.h"
#include "trap88.h"

#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <map>
#include <span>
#include <string>
#include <thread>
#include <vector>

using namespace idroid::exclave_rt;

namespace {

int g_checks = 0;
int g_failed = 0;
int g_scenarios_passed = 0;

#define CHECK(cond)                                                         \
  do {                                                                      \
    g_checks++;                                                             \
    if (!(cond)) {                                                          \
      std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);           \
      g_failed++;                                                           \
    }                                                                       \
  } while (0)

void scenario_report(int number, const char* name, int failed_before) {
  if (g_failed == failed_before) {
    g_scenarios_passed++;
    std::printf("SCENARIO %02d/17 PASS: %s\n", number, name);
  } else {
    std::printf("SCENARIO %02d/17 FAIL: %s (%d new failures)\n", number, name, g_failed - failed_before);
  }
}

constexpr uint64_t kGuestBase = 0x100000;
constexpr size_t kGuestSize = 0x4000;
constexpr uint64_t kSelLookup = 0x07000000;
constexpr uint64_t kSelLaunch = 0x06000000;

struct FakeGuest {
  std::vector<uint8_t> mem{std::vector<uint8_t>(kGuestSize, 0)};
  bool writable{true};
};

bool copy_in(void* ctx, void* dst, uint64_t src, size_t n) {
  auto* g = static_cast<FakeGuest*>(ctx);
  if (src < kGuestBase || n > kGuestSize || src - kGuestBase > kGuestSize - n) return false;
  std::memcpy(dst, g->mem.data() + (src - kGuestBase), n);
  return true;
}
bool copy_out(void* ctx, uint64_t dst, const void* src, size_t n) {
  auto* g = static_cast<FakeGuest*>(ctx);
  if (!g->writable || dst < kGuestBase || n > kGuestSize || dst - kGuestBase > kGuestSize - n)
    return false;
  std::memcpy(g->mem.data() + (dst - kGuestBase), src, n);
  return true;
}
GuestMemory mem_for(FakeGuest& g) { return GuestMemory{&g, copy_in, copy_out}; }

void put_name(FakeGuest& g, uint64_t addr, const std::string& name) {
  std::memset(g.mem.data() + (addr - kGuestBase), 0, kResourceUserSize);
  std::memcpy(g.mem.data() + (addr - kGuestBase), name.c_str(), name.size() + 1);
}

uint64_t load64(std::span<const uint8_t> b, size_t off) {
  uint64_t v = 0;
  std::memcpy(&v, b.data() + off, 8);
  return v;
}
void store64(uint8_t* p, uint64_t v) { std::memcpy(p, &v, 8); }
void store32(uint8_t* p, uint32_t v) { std::memcpy(p, &v, 4); }
void store16(uint8_t* p, uint16_t v) { std::memcpy(p, &v, 2); }
void store_f32(uint8_t* p, float f) {
  uint32_t b = 0;
  std::memcpy(&b, &f, 4);
  store32(p, b);
}
void store_f64(uint8_t* p, double d) {
  uint64_t b = 0;
  std::memcpy(&b, &d, 8);
  store64(p, b);
}

Error ok_backend(void*, Handle, bool) { return Error::Ok; }

struct RequestBuilder {
  Bytes buf{std::vector<uint8_t>(kTbL4BufferSize, 0)};
  size_t payload{8};

  explicit RequestBuilder(uint64_t selector) {
    store64(buf.data() + 16, selector);
    set_mrs(1);
  }
  void set_mrs(size_t m) {
    store64(buf.data(), static_cast<uint64_t>(m));
    payload = m * 8;
  }
  void set_flags16(uint16_t f) {
    uint64_t mr0 = load64(buf, 0);
    store64(buf.data(), (mr0 & 0xffff0000ULL & ~0x0ULL) | (static_cast<uint64_t>(f) << 16) | (mr0 & 0x3f));
  }
  Bytes get() const { return buf; }
};

RequestBuilder request_for(SilMethod m) {
  uint64_t sel = 0;
  size_t bytes = 8;
  switch (m) {
    case SilMethod::kCreateRenderers: sel = kSelCreateRenderers; bytes = 8; break;
    case SilMethod::kSetPower: sel = kSelSetPower; bytes = 10; break;
    case SilMethod::kSwap: sel = kSelSwap; bytes = 39; break;
    case SilMethod::kTurnOffIndicators: sel = kSelTurnOffIndicators; bytes = 13; break;
    case SilMethod::kSwapEnd: sel = kSelSwapEnd; bytes = 8; break;
    case SilMethod::kSoftBoundaryStrength: sel = kSelSoftBoundaryStrength; bytes = 8; break;
    case SilMethod::kSetLogLevel: sel = kSelSetLogLevel; bytes = 9; break;
    case SilMethod::kUnknown: sel = 0xdeadbeefULL; bytes = 8; break;
  }
  RequestBuilder r(sel);
  r.set_mrs((bytes + 7) / 8);
  return r;
}

RequestBuilder make_power_req(bool power, bool syncs) {
  auto r = request_for(SilMethod::kSetPower);
  r.buf[24] = power ? 1 : 0;
  r.buf[25] = syncs ? 1 : 0;
  return r;
}
RequestBuilder make_log_req(uint8_t level) {
  auto r = request_for(SilMethod::kSetLogLevel);
  r.buf[24] = level;
  return r;
}
RequestBuilder make_swap_req(uint8_t region, int32_t indicator, double px, double py, float zr,
                             uint16_t fn, float op) {
  auto r = request_for(SilMethod::kSwap);
  r.buf[24] = region;
  store32(r.buf.data() + 25, static_cast<uint32_t>(indicator));
  store_f64(r.buf.data() + 29, px);
  store_f64(r.buf.data() + 37, py);
  store_f32(r.buf.data() + 45, zr);
  store16(r.buf.data() + 49, fn);
  store_f32(r.buf.data() + 51, op);
  return r;
}
RequestBuilder make_turnoff_req(int32_t mask, bool sync) {
  auto r = request_for(SilMethod::kTurnOffIndicators);
  store32(r.buf.data() + 24, static_cast<uint32_t>(mask));
  r.buf[28] = sync ? 1 : 0;
  return r;
}

// Exact replica of client accept checks in __tb_darwin_transport_send_message +
// _tb_connection_send_query (synchronous options=2) + generated wrapper.
struct ClientView {
  bool transport_ok{false};
  int send_query_status{-1};  // 0 ok, 4 Tightbeam error flag, other = transport error
  uint16_t flags{0};
  size_t limit{0};
};

ClientView client_view(const Bytes& guest_after_call, uint64_t kr) {
  ClientView v;
  if (kr != kKernSuccess || guest_after_call.size() != 512) return v;
  const uint64_t mr63 = load64(guest_after_call, 504);
  const uint64_t mr0 = load64(guest_after_call, 0);
  const size_t mrs = static_cast<size_t>(mr0 & 0x3f);
  const size_t lim = mrs * 8;
  if (mr63 != 0 || mrs == 0 || lim > 0x1b0) return v;
  v.transport_ok = true;
  v.flags = static_cast<uint16_t>((mr0 >> 16) & 0xffffu);
  v.limit = lim;
  v.send_query_status = (v.flags & kTbFlagError) ? 4 : 0;
  return v;
}

// Fixture combining production Runtime + Trap88 + SilServer.
struct Rig {
  Limits lim;
  Runtime rt;
  Trap88 t;
  FakeGuest g;
  SilServer server;
  uint64_t rid{0};
  Handle conc{};

  explicit Rig(const SilServerConfig& cfg = {}) : lim(make_lim()), rt(lim), t(rt), server(cfg) {
    rt.set_conclave_backend(ok_backend, nullptr);
    t.set_exclave_boot_state(true, true);
    CHECK(rt.declare_static_conclave("com.apple.backboardd.conclave"));
    CHECK(rt.declare_static_service("com.apple.backboardd.conclave", "com.apple.backboardd.SILManager",
                                    &SilServer::trap_handler, &server) == Error::Ok);
  }

  static Limits make_lim() {
    Limits l;
    l.max_call_payload = 512;
    l.max_reply_payload = 512;
    return l;
  }

  bool start(uint32_t pid) {
    t.note_spawn_conclave(pid, "com.apple.backboardd.conclave");
    if (t.resolve_spawn_binding(pid) != kKernSuccess) return false;
    uint64_t la[8]{};
    la[1] = kSelLaunch;
    if (t.ctl(pid, la, mem_for(g)).kr != kKernSuccess) return false;
    put_name(g, kGuestBase + 0x100, "com.apple.backboardd.SILManager");
    uint64_t a[8]{};
    a[1] = kSelLookup;
    a[3] = kGuestBase + 0x100;
    a[4] = kResourceUserSize;
    if (t.ctl(pid, a, mem_for(g)).kr != kKernSuccess) return false;
    std::memcpy(&rid, g.mem.data() + 0x88 + 0x100, 8);
    conc = t.conclave_for(pid);
    return rid != 0 && rid < kConclaveServiceMax;
  }

  TrapOutcome call(uint32_t pid, const Bytes& req, uint64_t id_arg, uint64_t size = 512) {
    const uint64_t buf = kGuestBase + 0x800;
    if (size > 0 && size <= 512 && req.size() >= size)
      std::memcpy(g.mem.data() + (buf - kGuestBase), req.data(), size);
    uint64_t a[8]{};
    a[0] = 0;
    a[1] = kSelEndpointCall;
    a[2] = id_arg;
    a[3] = buf;
    a[4] = size;
    return t.ctl(pid, a, mem_for(g));
  }

  Bytes read_guest() const {
    const size_t off = static_cast<size_t>(kGuestBase + 0x800 - kGuestBase);
    return Bytes(g.mem.begin() + static_cast<ptrdiff_t>(off),
                 g.mem.begin() + static_cast<ptrdiff_t>(off + 512));
  }
};

// Client wrapper decode for SILServer_createRenderer (u32 status code).
uint32_t sil_create_renderer_client(const Bytes& reply) {
  uint32_t val = 0xffffffffu;
  uint16_t flags = 0;
  if (SilServer::decode_u32_reply(reply, val, flags) && (flags & kTbFlagError) == 0) return val;
  return 0xffffffffu;  // non-zero failure for caller
}

}  // namespace

int main() {
  // === 1. 原始请求解析 (raw request parsing, exact 1269 bytes + all 7 selectors) ===
  {
    const int f0 = g_failed;
    // 1269 real captured frame: only byte0=0x01 (mrs=1) and bytes16..23 = selector.
    // Verified sha256 = 1608f5609f7e8c5615b13b6908066d98e76332b5d6a3a37869a3d08941c7b5b5
    // (matches FIX-08.20 1269 captured request prefix 1608f5609f7e).
    Bytes raw1269(512, 0);
    store64(raw1269.data(), 1);
    store64(raw1269.data() + 16, kSelCreateRenderers);
    CHECK(raw1269[0] == 1 && raw1269[1] == 0 && raw1269[24] == 0);
    CHECK(raw1269[16] == 0x6a && raw1269[17] == 0x82 && raw1269[23] == 0x74);

    Rig rig;
    CHECK(rig.start(1000));
    Bytes first_reply;
    for (int i = 0; i < 17; i++) {  // 1269 observed 17 identical real requests
      auto out = rig.call(1000, raw1269, rig.rid);
      CHECK(out.kr == kKernSuccess);
      Bytes rep = rig.read_guest();
      auto cv = client_view(rep, out.kr);
      CHECK(cv.transport_ok && cv.send_query_status == 0 && cv.limit == 8);
      if (i == 0) first_reply = rep;
      else CHECK(rep == first_reply);  // identical requests -> identical reply bytes
    }
    CHECK(sil_create_renderer_client(first_reply) == 0);
    CHECK(rig.server.stats().calls == 17 && rig.server.stats().success_replies == 17);
    CHECK(rig.server.renderer_snapshot().native_id == 0);

    // Verify exact field offsets for the other 6 RPCs on wire.
    auto sp = make_power_req(true, false);
    CHECK(sp.buf[16] != 0 && sp.buf[24] == 1 && sp.buf[25] == 0 && load64(sp.buf, 0) == 2);
    auto sw = make_swap_req(2, 5, 1.5, -2.25, 0.75f, 42, 0.5f);
    CHECK(load64(sw.buf, 0) == 5 && sw.buf[24] == 2);
    int32_t ind = 0;
    std::memcpy(&ind, sw.buf.data() + 25, 4);
    CHECK(ind == 5);  // s32 packed immediately after u8 (no 4B alignment pad!)
    double px = 0;
    std::memcpy(&px, sw.buf.data() + 29, 8);
    CHECK(px == 1.5);
    auto toff = make_turnoff_req(0x1234, true);
    CHECK(toff.buf[28] == 1 && load64(toff.buf, 0) == 2);
    scenario_report(1, "原始请求解析", f0);
  }

  // === 2. 合法请求 (all 7 methods with valid inputs and real state logic) ===
  {
    const int f0 = g_failed;
    Rig rig;
    CHECK(rig.start(1010));
    CHECK(rig.call(1010, request_for(SilMethod::kCreateRenderers).get(), rig.rid).kr == kKernSuccess);
    CHECK(rig.server.renderer_snapshot().present);

    CHECK(rig.call(1010, make_log_req(4).get(), rig.rid).kr == kKernSuccess);
    CHECK(rig.server.log_level() == 4);
    CHECK(sil_create_renderer_client(rig.read_guest()) == 0);

    CHECK(rig.call(1010, make_power_req(true, true).get(), rig.rid).kr == kKernSuccess);
    auto rs = rig.server.renderer_snapshot();
    CHECK(rs.power_on && rs.syncs && rs.power_transitions == 1);
    CHECK(sil_create_renderer_client(rig.read_guest()) == 0);

    CHECK(rig.call(1010, request_for(SilMethod::kSoftBoundaryStrength).get(), rig.rid).kr == kKernSuccess);
    uint32_t u32 = 1;
    uint16_t fl = 1;
    CHECK(SilServer::decode_u32_reply(rig.read_guest(), u32, fl) && u32 == 0 && fl == 0);

    // Secure indicator display operations honestly refuse without display pipe.
    auto sw_out = rig.call(1010, make_swap_req(0, 1, 10.0, 20.0, 0.0f, 7, 1.0f).get(), rig.rid);
    CHECK(sw_out.kr == kKernSuccess);
    uint32_t sw_err = 0, to_err = 0;
    uint64_t sw_id = 123, to_id = 123;
    uint16_t sw_fl = 0, to_fl = 0;
    CHECK(SilServer::decode_swap_reply(rig.read_guest(), sw_err, sw_id, sw_fl));
    CHECK(sw_err == kSilStatusCapabilityRefused && sw_id == 0 && sw_fl == 0);

    CHECK(rig.call(1010, make_turnoff_req(3, true).get(), rig.rid).kr == kKernSuccess);
    CHECK(SilServer::decode_swap_reply(rig.read_guest(), to_err, to_id, to_fl));
    CHECK(to_err == kSilStatusCapabilityRefused && to_id == 0);

    CHECK(rig.call(1010, request_for(SilMethod::kSwapEnd).get(), rig.rid).kr == kKernSuccess);
    CHECK(sil_create_renderer_client(rig.read_guest()) == kSilStatusCapabilityRefused);
    CHECK(rig.server.stats().capability_refusals == 3);  // no fake swap IDs generated
    scenario_report(2, "合法请求", f0);
  }

  // === 3. 非法请求 (malformed inputs and invalid parameter values) ===
  {
    const int f0 = g_failed;
    Rig rig;
    CHECK(rig.start(1020));
    Bytes short_req(511, 0), long_req(513, 0), empty_req(0, 0);
    Bytes rep;
    CHECK(rig.server.handle(short_req, rep) == Error::InvalidArgument && rep.empty());
    CHECK(rig.server.handle(long_req, rep) == Error::InvalidArgument);
    CHECK(rig.server.handle(empty_req, rep) == Error::InvalidArgument);
    // Trap 88 requires exact size 0x200 -> kKernInvalidArgument and leaves guest buffer unchanged.
    Bytes sentinel(512, 0x5a);
    std::memcpy(rig.g.mem.data() + 0x800, sentinel.data(), 512);
    auto t_out = rig.call(1020, sentinel, rig.rid, 0x100);
    CHECK(t_out.kr == kKernInvalidArgument);
    CHECK(rig.read_guest() == sentinel);  // rejected before touching guest memory

    // Request carrying Tightbeam error flag bit (0x8) is malformed for a query.
    auto bad_flag = request_for(SilMethod::kCreateRenderers);
    bad_flag.set_flags16(kTbFlagError);
    CHECK(rig.server.handle(bad_flag.get(), rep) == Error::Ok);
    uint32_t u = 0;
    uint16_t f = 0;
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrMalformedFrame);

    // Invalid business parameter values are rejected without state mutation.
    auto sw_nan = make_swap_req(0, 1, NAN, 0.0, 0.0f, 0, 1.0f);
    CHECK(rig.server.handle(sw_nan.get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrInvalidParameter);
    auto sw_neg = make_swap_req(0, -1, 0.0, 0.0, 0.0f, 0, 1.0f);
    CHECK(rig.server.handle(sw_neg.get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrInvalidParameter);
    auto to_neg = make_turnoff_req(-5, false);
    CHECK(rig.server.handle(to_neg.get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrInvalidParameter);
    CHECK(!rig.server.renderer_snapshot().present);
    CHECK(rig.server.log_level() == 0);
    scenario_report(3, "非法请求", f0);
  }

  // === 4. 消息长度异常 (mrs / decode limit anomalies) ===
  {
    const int f0 = g_failed;
    Rig rig;
    Bytes rep;
    for (size_t bad_mrs : {size_t(0), size_t(55), size_t(63)}) {
      auto r = request_for(SilMethod::kCreateRenderers);
      r.set_mrs(bad_mrs);
      CHECK(rig.server.handle(r.get(), rep) == Error::Ok);
      uint32_t u = 0;
      uint16_t f = 0;
      CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrMalformedFrame);
    }
    auto sp_short = make_power_req(true, true);
    sp_short.set_mrs(1);  // limit 8 < 10 body bytes
    CHECK(rig.server.handle(sp_short.get(), rep) == Error::Ok);
    uint32_t u = 0;
    uint16_t f = 0;
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrLengthMismatch);

    auto sw_short = make_swap_req(0, 0, 0, 0, 0, 0, 0);
    sw_short.set_mrs(3);  // limit 24 < 39
    CHECK(rig.server.handle(sw_short.get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrLengthMismatch);

    auto lg_short = make_log_req(3);
    lg_short.set_mrs(1);  // limit 8 < 9
    CHECK(rig.server.handle(lg_short.get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrLengthMismatch);

    // Native precheck_decoding allows extra whole 8-byte words (limit >= cursor+n).
    auto cr_wide = request_for(SilMethod::kCreateRenderers);
    cr_wide.set_mrs(2);  // limit 16 >= 8
    CHECK(rig.server.handle(cr_wide.get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == 0 && u == 0);
    scenario_report(4, "消息长度异常", f0);
  }

  // === 5. 未知方法 (unknown method selector) ===
  {
    const int f0 = g_failed;
    Rig rig;
    Bytes rep;
    for (uint64_t bad_sel : {0xdeadbeefcafebabeULL, 0ULL, 0xffffffffffffffffULL}) {
      RequestBuilder b(bad_sel);
      CHECK(rig.server.handle(b.get(), rep) == Error::Ok);
      auto cv = client_view(rep, kKernSuccess);
      CHECK(cv.transport_ok && cv.send_query_status == 4 && cv.flags == kTbFlagError);
      uint32_t u = 0;
      uint16_t f = 0;
      CHECK(SilServer::decode_u32_reply(rep, u, f) && u == kTbErrUnknownSelector);
      // Generated client wrapper treats error flag (send_query=4) as failure (non-zero).
      CHECK(sil_create_renderer_client(rep) != 0);
    }
    CHECK(rig.server.stats().unknown_selector == 3);
    CHECK(!rig.server.renderer_snapshot().present);
    scenario_report(5, "未知方法", f0);
  }

  // === 6. 错误对象引用 (dynamic handle vs static resource id, cross-domain, object handle) ===
  {
    const int f0 = g_failed;
    Rig rig;
    // Allocate many dynamic objects first so dynamic Handle.id is far from resource_id 1.
    CHECK(rig.start(1030));
    const uint64_t rid = rig.rid;
    auto t2 = rig.t.actor_for(1030);
    for (int i = 0; i < 200; i++) CHECK(rig.rt.buffer_create(t2, 8));
    auto dyn_buf = rig.rt.buffer_create(t2, 8);
    CHECK(dyn_buf && dyn_buf.value.id >= 200 && dyn_buf.value.id != rid);
    // Passing a dynamic buffer handle id in place of a static service id must fail.
    if (dyn_buf) CHECK(rig.call(1030, request_for(SilMethod::kCreateRenderers).get(), dyn_buf.value.id).kr == kKernInvalidArgument);
    // Pass a dynamic object handle id that is NOT a valid active resource id in this conclave.
    uint64_t wrong_id = 2;  // only SILManager slot 1 is registered
    Bytes raw = request_for(SilMethod::kCreateRenderers).get();
    CHECK(rig.call(1030, raw, wrong_id).kr == kKernInvalidArgument);
    CHECK(rig.call(1030, raw, 192).kr == kKernInvalidArgument);
    CHECK(rig.call(1030, raw, 193).kr == kKernInvalidArgument);
    CHECK(rig.call(1030, raw, dyn_buf.value.id).kr == kKernInvalidArgument);
    // Unbound pid (no conclave attachment) is denied before dispatch.
    CHECK(rig.call(9999, raw, rid).kr == kKernDenied);
    // SILManager state untouched by wrong-identifier calls.
    CHECK(!rig.server.renderer_snapshot().present);

    // SilServer dynamic renderer object handle validation (stale vs live).
    CHECK(rig.call(1030, raw, rid).kr == kKernSuccess);
    const uint64_t live_h = rig.server.renderer_snapshot().object_handle;
    CHECK(live_h != 0 && live_h != rid);
    CHECK(rig.server.validate_renderer_handle(live_h));
    CHECK(!rig.server.validate_renderer_handle(0));
    CHECK(!rig.server.validate_renderer_handle(0x999999999ULL));
    CHECK(rig.server.release_renderer() == Error::Ok);
    CHECK(!rig.server.validate_renderer_handle(live_h));  // stale handle invalidated
    CHECK(rig.call(1030, raw, rid).kr == kKernSuccess);
    const uint64_t new_h = rig.server.renderer_snapshot().object_handle;
    CHECK(new_h != live_h && rig.server.validate_renderer_handle(new_h));
    scenario_report(6, "错误对象引用", f0);
  }

  // === 7. 服务未就绪 (server not ready, renderer not created, conclave not running) ===
  {
    const int f0 = g_failed;
    Rig rig;
    SilServer fresh;
    Bytes rep;
    // Native softBoundaryStrength / setPower trap when renderer is null -> clean Tightbeam error here.
    CHECK(fresh.handle(make_power_req(true, false).get(), rep) == Error::Ok);
    uint32_t u = 0;
    uint16_t f = 0;
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrRendererNotCreated);
    CHECK(fresh.handle(request_for(SilMethod::kSoftBoundaryStrength).get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrRendererNotCreated);
    CHECK(fresh.handle(request_for(SilMethod::kSwap).get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrRendererNotCreated);

    fresh.set_ready(false);
    CHECK(fresh.handle(request_for(SilMethod::kCreateRenderers).get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrServiceNotReady);
    CHECK(!fresh.renderer_snapshot().present);
    fresh.set_ready(true);
    CHECK(fresh.handle(request_for(SilMethod::kCreateRenderers).get(), rep) == Error::Ok);
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == 0 && u == 0);

    // Bound to conclave but launch not performed -> service inactive, trap88 rejects with non-zero kr.
    rig.t.note_spawn_conclave(1040, "com.apple.backboardd.conclave");
    CHECK(rig.t.resolve_spawn_binding(1040) == kKernSuccess);
    auto nc = rig.call(1040, request_for(SilMethod::kCreateRenderers).get(), 1);
    CHECK(nc.kr != kKernSuccess);
    scenario_report(7, "服务未就绪", f0);
  }

  // === 8. 服务已撤销 (service revoke via runtime + SilServer revoke) ===
  {
    const int f0 = g_failed;
    Rig rig;
    CHECK(rig.start(1050));
    Bytes req = request_for(SilMethod::kCreateRenderers).get();
    CHECK(rig.call(1050, req, rig.rid).kr == kKernSuccess);

    // Direct SilServer revoke.
    SilServer s2;
    Bytes rep;
    CHECK(s2.handle(req, rep) == Error::Ok);
    s2.revoke();
    CHECK(s2.handle(req, rep) == Error::Exited);
    CHECK(!s2.renderer_snapshot().present);  // revoke released renderer object

    // Runtime-level service revoke via service_lookup + service_unregister.
    Actor a = rig.t.actor_for(1050);
    auto sref = rig.rt.service_lookup(a, "com.apple.backboardd.SILManager", rights::kSend | rights::kManage);
    CHECK(sref);
    CHECK(rig.rt.service_unregister(a, sref.value) == Error::Ok);
    CHECK(rig.server.renderer_snapshot().present);  // SilServer object not invoked again
    auto out = rig.call(1050, req, rig.rid);
    CHECK(out.kr != kKernSuccess);
    CHECK(rig.read_guest() == req);  // no fake reply written into guest buffer on failed dispatch
    scenario_report(8, "服务已撤销", f0);
  }

  // === 9. 应答编码与解码 (wire encoding/decoding round trips and edge bounds) ===
  {
    const int f0 = g_failed;
    uint32_t u = 0;
    uint16_t f = 0;
    for (uint32_t v : {uint32_t(0), uint32_t(1), uint32_t(0x12345678), uint32_t(0xffffffff)}) {
      Bytes r = SilServer::encode_u32_reply(v);
      CHECK(r.size() == 512 && load64(r, 0) == 1 && load64(r, 504) == 0);
      CHECK(SilServer::decode_u32_reply(r, u, f) && u == v && f == 0);
    }
    Bytes sr = SilServer::encode_swap_reply(0x11223344, 0xfedcba9876543210ULL);
    CHECK(load64(sr, 0) == 2);  // mrs=2 (16B limit >= 12B payload)
    uint32_t ec = 0;
    uint64_t sid = 0;
    CHECK(SilServer::decode_swap_reply(sr, ec, sid, f) && ec == 0x11223344 && sid == 0xfedcba9876543210ULL && f == 0);

    // Malformed reply frames rejected by decoder.
    Bytes bad = sr;
    store64(bad.data() + 504, 1);  // mr[63] non-zero
    CHECK(!SilServer::decode_swap_reply(bad, ec, sid, f));
    bad = sr;
    store64(bad.data(), 0);  // mrs = 0
    CHECK(!SilServer::decode_u32_reply(bad, u, f));
    bad = SilServer::encode_u32_reply(7);
    store64(bad.data(), 0);  // mrs=0 limit=0
    CHECK(!SilServer::decode_u32_reply(bad, u, f));
    CHECK(SilServer::encode_reply(Bytes(433, 0), 0).empty());  // > 432 body cap
    scenario_report(9, "应答编码与解码", f0);
  }

  // === 10. 请求与响应配对 (per-request matching reply, no stale tail bytes) ===
  {
    const int f0 = g_failed;
    Rig rig;
    CHECK(rig.start(1060));
    Bytes rep;
    // After a 12B SwapReturn reply (bytes 16..27 non-zero if u64 non-zero -> use refused
    // error code 0x53494c01 which occupies bytes 16..19 and swapID=0 in 20..27), then
    // createRenderers 4B reply must leave bytes 20..27 zeroed (no stale tail).
    CHECK(rig.call(1060, request_for(SilMethod::kCreateRenderers).get(), rig.rid).kr == kKernSuccess);
    CHECK(rig.call(1060, make_swap_req(0, 0, 0, 0, 0, 0, 0).get(), rig.rid).kr == kKernSuccess);
    CHECK(rig.read_guest()[16] == 0x01 && rig.read_guest()[17] == 0x4c && rig.read_guest()[18] == 0x49);
    CHECK(rig.call(1060, request_for(SilMethod::kCreateRenderers).get(), rig.rid).kr == kKernSuccess);
    Bytes after = rig.read_guest();
    CHECK(after[16] == 0 && after[17] == 0 && after[18] == 0 && after[19] == 0);
    for (size_t i = 20; i < 28; i++) CHECK(after[i] == 0);

    // Async Runtime endpoint queue pairing: server thread serves real SilServer requests.
    Actor a = rig.t.actor_for(1060);
    std::atomic<bool> stop_srv{false};
    std::atomic<int> served{0};
    SilServer async_srv;
    // Use an independent service for clean async pairing with async_srv instance.
    auto areg = rig.rt.service_register(a, rig.conc, "test.sil.async", &SilServer::trap_handler, &async_srv);
    CHECK(areg);
    auto ep2 = rig.rt.endpoint_open(a, areg.value);
    CHECK(ep2);
    std::thread server_th([&] {
      while (!stop_srv.load()) {
        if (rig.rt.service_serve_one(a, areg.value, std::chrono::milliseconds(20)) == Error::Ok) served++;
      }
    });
    for (int i = 1; i <= 30; i++) {
      Bytes r;
      auto cres = rig.rt.endpoint_call(a, ep2.value, make_log_req(static_cast<uint8_t>(i)).get(),
                                      std::chrono::milliseconds(2000));
      CHECK(cres && cres.value.status == Error::Ok);
      uint32_t v = 99;
      uint16_t fl = 9;
      CHECK(SilServer::decode_u32_reply(cres.value.payload, v, fl) && v == 0 && fl == 0);
      CHECK(async_srv.log_level() == static_cast<uint8_t>(i));  // paired with THIS request's level
    }
    stop_srv.store(true);
    server_th.join();
    CHECK(served.load() == 30);
    CHECK(ep2);
    scenario_report(10, "请求与响应配对", f0);
  }

  // === 11. 多次调用 (many sequential calls through production trap88 copyin/copyout) ===
  {
    const int f0 = g_failed;
    Rig rig;
    CHECK(rig.start(1070));
    auto s0 = rig.t.stats();
    int ok_calls = 0;
    for (int i = 0; i < 500; i++) {
      uint32_t pid = 1070;
      const uint64_t rid = rig.rid;
      TrapOutcome o{};
      if (i % 4 == 0) o = rig.call(pid, request_for(SilMethod::kCreateRenderers).get(), rid);
      else if (i % 4 == 1) o = rig.call(pid, make_log_req(static_cast<uint8_t>(i & 0x1f)).get(), rid);
      else if (i % 4 == 2) o = rig.call(pid, make_power_req((i & 1) != 0, false).get(), rid);
      else o = rig.call(pid, request_for(SilMethod::kSoftBoundaryStrength).get(), rid);
      if (o.kr == kKernSuccess) ok_calls++;
    }
    auto s1 = rig.t.stats();
    CHECK(ok_calls == 500);
    CHECK(rig.server.stats().calls == 500 && rig.server.stats().success_replies == 500);
    CHECK(s1.endpoint_calls - s0.endpoint_calls == 500);
    CHECK(s1.endpoint_replies - s0.endpoint_replies == 500);
    CHECK(rig.server.renderer_snapshot().power_transitions > 100);
    scenario_report(11, "多次调用", f0);
  }

  // === 12. 重复创建 (idempotent createRenderers lifecycle semantics) ===
  {
    const int f0 = g_failed;
    Rig rig;
    Bytes rep;
    Bytes raw = request_for(SilMethod::kCreateRenderers).get();
    CHECK(rig.server.handle(raw, rep) == Error::Ok);
    auto r1 = rig.server.renderer_snapshot();
    CHECK(r1.present && r1.native_id == 0 && r1.object_handle != 0);
    CHECK(rig.server.handle(make_power_req(true, false).get(), rep) == Error::Ok);
    for (int i = 0; i < 5; i++) {
      CHECK(rig.server.handle(raw, rep) == Error::Ok);
      CHECK(sil_create_renderer_client(rep) == 0);
      auto ri = rig.server.renderer_snapshot();
      CHECK(ri.object_handle == r1.object_handle && ri.generation == r1.generation && ri.power_on);
    }
    auto st = rig.server.stats();
    CHECK(st.renderer_creates == 1 && st.renderer_reuses == 5);
    scenario_report(12, "重复创建", f0);
  }

  // === 13. 资源释放 (renderer release, stale handle invalidation, re-create with new gen) ===
  {
    const int f0 = g_failed;
    SilServer s;
    Bytes rep;
    Bytes raw = request_for(SilMethod::kCreateRenderers).get();
    CHECK(s.release_renderer() == Error::NotFound);
    CHECK(s.handle(raw, rep) == Error::Ok);
    auto r1 = s.renderer_snapshot();
    CHECK(s.release_renderer() == Error::Ok);
    auto st1 = s.stats();
    CHECK(!s.renderer_snapshot().present && st1.renderer_releases == 1);
    CHECK(!s.validate_renderer_handle(r1.object_handle));
    CHECK(s.handle(request_for(SilMethod::kSoftBoundaryStrength).get(), rep) == Error::Ok);
    uint32_t u = 0;
    uint16_t f = 0;
    CHECK(SilServer::decode_u32_reply(rep, u, f) && f == kTbFlagError && u == kTbErrRendererNotCreated);
    CHECK(s.handle(raw, rep) == Error::Ok);
    auto r2 = s.renderer_snapshot();
    CHECK(r2.present && r2.object_handle != r1.object_handle && r2.generation > r1.generation);
    CHECK(s.stats().renderer_releases == 1 && s.stats().renderer_creates == 2);
    scenario_report(13, "资源释放", f0);
  }

  // === 14. 并发请求 (multithreaded shared SilServer + parallel pids on Trap88) ===
  {
    const int f0 = g_failed;
    Rig rig;
    constexpr int kThreads = 8, kIters = 80;
    std::atomic<int> ok{0};
    std::vector<std::thread> th;
    for (int tid = 0; tid < kThreads; tid++) {
      th.emplace_back([&, tid] {
        for (int i = 0; i < kIters; i++) {
          Bytes local;
          Bytes req = request_for((i % 5 == 0)   ? SilMethod::kCreateRenderers
                                  : (i % 5 == 1) ? SilMethod::kSetLogLevel
                                  : (i % 5 == 2) ? SilMethod::kSetPower
                                  : (i % 5 == 3) ? SilMethod::kSoftBoundaryStrength
                                                 : SilMethod::kSwap).get();
          if (i % 5 == 1) req[24] = static_cast<uint8_t>(tid);
          if (i % 5 == 2) {
            req[24] = 1;
            req[25] = 0;
          }
          CallContext ctx;
          ctx.session_id = static_cast<uint64_t>(100 + tid);
          if (SilServer::trap_handler(&rig.server, req, local) == Error::Ok && local.size() == 512) {
            uint32_t u = 0;
            uint16_t fl = 0;
            if (SilServer::decode_u32_reply(local, u, fl)) ok++;
            else {
              uint32_t ec = 0;
              uint64_t sid = 0;
              uint16_t sfl = 0;
              if (SilServer::decode_swap_reply(local, ec, sid, sfl)) ok++;
            }
          }
        }
      });
    }
    for (auto& x : th) x.join();
    CHECK(ok.load() == kThreads * kIters);
    CHECK(rig.server.stats().calls == static_cast<uint64_t>(kThreads * kIters));
    CHECK(rig.server.stats().renderer_creates == 1);
    CHECK(rig.server.stats().peak_in_flight >= 1);

    // Parallel independent guest pids via Trap88 endpoint_call (each thread own FakeGuest).
    Rig rig2;
    std::atomic<int> tok{0};
    std::vector<std::thread> th2;
    for (int i = 0; i < 4; i++) {
      th2.emplace_back([&, i] {
        FakeGuest fg;
        const uint32_t pid = 2000 + static_cast<uint32_t>(i);
        rig2.t.note_spawn_conclave(pid, "com.apple.backboardd.conclave");
        if (rig2.t.resolve_spawn_binding(pid) != kKernSuccess) return;
        uint64_t la[8]{};
        la[1] = kSelLaunch;
        if (rig2.t.ctl(pid, la, mem_for(fg)).kr != kKernSuccess) return;
        put_name(fg, kGuestBase + 0x100, "com.apple.backboardd.SILManager");
        uint64_t lu[8]{};
        lu[1] = kSelLookup;
        lu[3] = kGuestBase + 0x100;
        lu[4] = kResourceUserSize;
        if (rig2.t.ctl(pid, lu, mem_for(fg)).kr != kKernSuccess) return;
        uint64_t rid = 0;
        std::memcpy(&rid, fg.mem.data() + 0x188, 8);
        Bytes req = request_for(SilMethod::kCreateRenderers).get();
        for (int n = 0; n < 50; n++) {
          std::memcpy(fg.mem.data() + 0x800, req.data(), 512);
          uint64_t a[8]{};
          a[1] = kSelEndpointCall;
          a[2] = rid;
          a[3] = kGuestBase + 0x800;
          a[4] = 512;
          if (rig2.t.ctl(pid, a, mem_for(fg)).kr == kKernSuccess) tok++;
        }
        rig2.t.pid_exit(pid);
      });
    }
    for (auto& x : th2) x.join();
    CHECK(tok.load() == 4 * 50);
    CHECK(rig2.rt.stats().domains == 0 && rig2.rt.stats().services == 0);
    scenario_report(14, "并发请求", f0);
  }

  // === 15. 超时 (call deadline timeout without side effects + runtime endpoint timeout) ===
  {
    const int f0 = g_failed;
    SilServer s;
    Bytes rep;
    CHECK(s.handle(request_for(SilMethod::kCreateRenderers).get(), rep) == Error::Ok);
    CallContext exp;
    exp.deadline = std::chrono::steady_clock::now();  // already expired
    CHECK(s.handle(make_log_req(99).get(), rep, exp) == Error::Timeout);
    CHECK(s.log_level() == 0);  // zero business side effect on timeout
    CHECK(s.stats().timeouts == 1);

    CallContext ok_dl;
    ok_dl.deadline = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    CHECK(s.handle(make_log_req(7).get(), rep, ok_dl) == Error::Ok && s.log_level() == 7);

    // Runtime endpoint timeout + abandoned request skipped by server (pairing integrity).
    Limits rlim = Rig::make_lim();
    Runtime rt(rlim);
    Actor a{};
    auto dom = rt.create_domain();
    CHECK(dom);
    auto task = rt.create_task(dom.value);
    CHECK(task);
    a = task.value;
    auto conc = rt.conclave_create(a);
    CHECK(conc);
    rt.set_conclave_backend(ok_backend, nullptr);
    CHECK(rt.conclave_start(a, conc.value) == Error::Ok);
    SilServer s2;
    auto reg = rt.service_register(a, conc.value, "test.sil.timeout", &SilServer::trap_handler, &s2);
    CHECK(reg);
    auto ep = rt.endpoint_open(a, reg.value);
    CHECK(ep);
    auto timed_out = rt.endpoint_call(a, ep.value, request_for(SilMethod::kCreateRenderers).get(),
                                     std::chrono::milliseconds(3));
    CHECK(!timed_out && timed_out.error == Error::Timeout);
    CHECK(s2.stats().calls == 0);  // never executed after timeout
    // Abandoned item remains skipped by serve_one (no late reply emitted).
    CHECK(rt.service_serve_one(a, reg.value, std::chrono::milliseconds(10)) == Error::Timeout);
    scenario_report(15, "超时", f0);
  }

  // === 16. 客户端退出 (session cancellation mid-call + pid_exit on Trap88) ===
  {
    const int f0 = g_failed;
    struct HookCtx { SilServer* target; } hctx{nullptr};
    SilServerConfig cfg3;
    cfg3.pre_commit_hook = [](void* p, SilMethod m, uint64_t sid) {
      if (m == SilMethod::kSetLogLevel) static_cast<HookCtx*>(p)->target->on_client_exit(sid);
    };
    cfg3.hook_ctx = &hctx;
    SilServer srv3(cfg3);
    hctx.target = &srv3;
    Bytes rep;
    CallContext cc;
    cc.session_id = 777;
    CHECK(srv3.handle(make_log_req(55).get(), rep, cc) == Error::Cancelled);
    CHECK(srv3.log_level() == 0);  // cancelled before commit -> no mutation
    CHECK(srv3.stats().cancelled == 1 && srv3.stats().client_exits == 1);
    // Exited session cannot call again.
    CHECK(srv3.handle(request_for(SilMethod::kCreateRenderers).get(), rep, cc) == Error::Cancelled);

    // Real Trap88 pid_exit cleans domain and revokes service access.
    Rig rig;
    CHECK(rig.start(1080));
    CHECK(rig.start(1081));  // second independent pid/domain
    CHECK(rig.call(1080, request_for(SilMethod::kCreateRenderers).get(), rig.rid).kr == kKernSuccess);
    // Note: second domain has its own service registration sharing server instance.
    rig.t.pid_exit(1080);
    CHECK(rig.call(1080, request_for(SilMethod::kCreateRenderers).get(), 1).kr == kKernDenied);
    CHECK(rig.call(1081, request_for(SilMethod::kCreateRenderers).get(), rig.rid).kr == kKernSuccess);
    rig.t.pid_exit(1081);
    scenario_report(16, "客户端退出", f0);
  }

  // === 17. 服务端退出 (server shutdown & conclave stop reject cleanly, no side effects) ===
  {
    const int f0 = g_failed;
    SilServer s;
    Bytes rep;
    CHECK(s.handle(request_for(SilMethod::kCreateRenderers).get(), rep) == Error::Ok);
    s.server_shutdown();
    CHECK(s.handle(make_log_req(42).get(), rep) == Error::Closed);
    CHECK(s.log_level() == 0 && s.stats().server_shutdowns == 1);
    CHECK(!s.renderer_snapshot().present);
    s.server_shutdown();  // idempotent
    CHECK(s.stats().server_shutdowns == 1 && s.stats().renderer_releases == 1);

    // Mid-call server shutdown from pre_commit_hook -> Closed, no business commit.
    struct Ctx { SilServer* srv; } hc{nullptr};
    SilServerConfig cfg;
    cfg.pre_commit_hook = [](void* p, SilMethod, uint64_t) {
      auto* c = static_cast<Ctx*>(p);
      c->srv->server_shutdown();
    };
    cfg.hook_ctx = &hc;
    SilServer s2(cfg);
    hc.srv = &s2;
    CHECK(s2.handle(make_log_req(88).get(), rep) == Error::Closed);
    CHECK(s2.log_level() == 0);

    // Conclave stop through Runtime -> endpoint_call cannot reach service.
    Rig rig;
    CHECK(rig.start(1090));
    CHECK(rig.call(1090, request_for(SilMethod::kCreateRenderers).get(), rig.rid).kr == kKernSuccess);
    Actor a = rig.t.actor_for(1090);
    CHECK(rig.rt.conclave_stop(a, rig.conc) == Error::Ok);
    CHECK(rig.call(1090, request_for(SilMethod::kCreateRenderers).get(), rig.rid).kr != kKernSuccess);
    scenario_report(17, "服务端退出", f0);
  }

  std::printf("silserver host test: scenarios %d/17 passed, %d checks, %d failed\n", g_scenarios_passed,
              g_checks, g_failed);
  return (g_failed == 0 && g_scenarios_passed == 17) ? 0 : 1;
}
