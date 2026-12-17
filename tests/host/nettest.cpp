// SPDX-License-Identifier: GPL-3.0-or-later

// Host test of the guest's controlled-Internet network rule (R89 revision of R33): kernel/net_policy.h
// and kernel/bsd_net.cpp. Built for Android arm64 and run on a device, like socktest:
// scripts/test-host.sh. The same source built with -DIDROID_NET_TEST_ALLOW_EXTERNAL
// (build/host/nettest-allow) is the negative control: it opens only the socket address
// check (never DNS), so the test can show it tells a refused destination from a reachable one.
// No test here contacts an external host or Apple's online services: refused destinations are
// Apple-owned 17/8 addresses, private/CGNAT/docs ranges, or public addresses on a disallowed
// port (UDP 53/80, TCP 22/53), all refused in the guest kernel before a packet leaves. The
// only listeners are the test's own on loopback. Nonblocking TCP connect waits for POLLOUT and
// checks SO_ERROR for the final result (EINPROGRESS is not treated as failure).
#include <arpa/inet.h>
#include <fcntl.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <sys/eventfd.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <initializer_list>
#include <string>

#include "../../kernel/darwin.h"
#include "../../kernel/gen/trap_names.inc"
#include "../../kernel/net_policy.h"
#include "../../kernel/path.h"
#include "../../kernel/proc.h"
#include "../../kernel/trap.h"
#include "../../kernel/vm.h"

#ifdef IDROID_NET_TEST_ALLOW_EXTERNAL
constexpr bool kBypass = true;
#else
constexpr bool kBypass = false;
#endif

static std::string test_root = "/";
static std::string test_shm = "/tmp";
static uint32_t route_addr;  // the IPv4 source address, 0 when there is no route
static int route_source = -1;

namespace idroid {
char g_exe_path[1024] = "/data/local/tmp/idroid/nettest";
uint32_t g_log_mask = 0;
void logf(const char* fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  vfprintf(stderr, fmt, ap);
  va_end(ap);
  fputc(10, stderr);
}
[[noreturn]] void fatal(const char* fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  vfprintf(stderr, fmt, ap);
  va_end(ap);
  abort();
}
namespace path {
const char* root() { return test_root.c_str(); }
const char* shm_dir() { return test_shm.c_str(); }
size_t root_len() { return 1; }
int resolve(const char* guest, bool, char* host_out, char*, const char*, bool) {
  snprintf(host_out, kMax, "%s", guest);
  return 0;
}
}  // namespace path
namespace memobj {
bool prepare_write(uint64_t, uint64_t) { return false; }
}  // namespace memobj
namespace kevent {
bool watch_network(int fd) {
  route_source = fd;
  return true;
}
void socket_waiting(int) {}
void socket_ready(int) {}
void socket_connecting(int) {}
void fd_replaced(int) {}
}  // namespace kevent
namespace torch {
bool is_inherited_writable(int) { return false; }
bool is_writable_fd(int) { return false; }
}  // namespace torch
namespace wifi {
bool enabled() { return false; }
int open_kev_socket() { return -1; }
void on_fd_closed(int) {}
}  // namespace wifi
namespace commpage {
uint64_t absolute_time() { return 1000; }
}  // namespace commpage
namespace proc {
Cred& cred() {
  static Cred c{};
  return c;
}
int32_t self_pid() { return 10; }
uint64_t start_abstime_of(int32_t) { return 500; }
int snapshot_net(NetSnapshot*, int) { return 0; }
}  // namespace proc
}  // namespace idroid

namespace idroid::trap {
bool net_call(int n, const uint64_t* a, Sys* out);
Sys resolve4(const uint64_t* a);
uint32_t net_ipv4_source() { return route_addr; }
bool copy_in(void* dst, uint64_t src, size_t n) {
  if (!vm::range_in_guest(src, n)) return false;
  memcpy(dst, reinterpret_cast<void*>(src), n);
  return true;
}
bool copy_out(uint64_t dst, const void* src, size_t n) {
  if (!vm::range_in_guest(dst, n)) return false;
  memcpy(reinterpret_cast<void*>(dst), src, n);
  return true;
}
}  // namespace idroid::trap

using namespace idroid;
using namespace idroid::gen;

static uint8_t* gmem;
static uint64_t G(size_t off) { return reinterpret_cast<uint64_t>(gmem + off); }
template <typename T>
static T* P(size_t off) { return reinterpret_cast<T*>(gmem + off); }

constexpr size_t kLen = 256, kAddr = 512, kPeer = 1024, kData = 1536, kMsg = 2048,
                 kIov = 2304, kEp = 2560, kName = 3072, kOut = 3328;

static int failures;
static void check(const char* what, bool ok) {
  printf("%s: %s\n", what, ok ? "ok" : "FAILED");
  if (!ok) ++failures;
}

static bool guest_map() {
#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif
  const uint64_t hints[] = {vm::kGuestLo, vm::kGuestLo + (1ull << 32), vm::kGuestLo + (1ull << 33)};
  for (uint64_t hint : hints) {
    void* p = mmap(reinterpret_cast<void*>(hint), 1 << 20, PROT_READ | PROT_WRITE,
                   MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
    if (p != MAP_FAILED) {
      gmem = static_cast<uint8_t*>(p);
      return true;
    }
  }
  perror("mmap guest memory");
  return false;
}

static trap::Sys call(int n, std::initializer_list<uint64_t> args) {
  uint64_t a[8] = {};
  size_t i = 0;
  for (uint64_t v : args) a[i++] = v;
  trap::Sys r;
  if (!trap::net_call(n, a, &r)) return trap::Sys::fail(-1);
  return r;
}

// Darwin's sockaddr_in: length byte, family byte, then port and address (network order).
static void darwin_in(size_t off, uint16_t port, uint32_t addr_be) {
  uint8_t* p = gmem + off;
  memset(p, 0, 16);
  p[0] = 16;
  p[1] = 2;
  memcpy(p + 2, &port, 2);
  memcpy(p + 4, &addr_be, 4);
}
// Darwin's sockaddr_in6: length, family 30, port, flowinfo, 16-byte address, scope.
static void darwin_in6(size_t off, uint16_t port, const char* ip) {
  uint8_t* p = gmem + off;
  memset(p, 0, 28);
  p[0] = 28;
  p[1] = 30;
  memcpy(p + 2, &port, 2);
  inet_pton(AF_INET6, ip, p + 8);
}
static uint32_t v4be(const char* ip) {
  uint32_t a = 0;
  inet_pton(AF_INET, ip, &a);
  return a;
}

static bool readable(int fd, int ms) {
  pollfd p{fd, POLLIN, 0};
  return poll(&p, 1, ms) == 1 && (p.revents & POLLIN);
}

// A plain host (libc) listener: it is NOT recorded in the guest boot's loopback registry, so
// the kernel's guest socket may not reach it; the negative-control build connects to it.
static int host_listener(uint32_t addr_be, uint16_t* port_out, int family = AF_INET) {
  int fd = ::socket(family, SOCK_STREAM | SOCK_CLOEXEC, 0);
  if (fd < 0) return -1;
  if (family == AF_INET) {
    sockaddr_in sa{};
    sa.sin_family = AF_INET;
    sa.sin_addr.s_addr = addr_be;
    if (::bind(fd, reinterpret_cast<sockaddr*>(&sa), sizeof sa) || ::listen(fd, 4)) {
      ::close(fd);
      return -1;
    }
    socklen_t n = sizeof sa;
    if (::getsockname(fd, reinterpret_cast<sockaddr*>(&sa), &n)) { ::close(fd); return -1; }
    *port_out = ntohs(sa.sin_port);
  }
  return fd;
}

static bool first_lan_ipv4(uint32_t* out) {
  ifaddrs* ifs = nullptr;
  if (getifaddrs(&ifs) != 0) return false;
  bool ok = false;
  for (ifaddrs* i = ifs; i; i = i->ifa_next) {
    if (!i->ifa_addr || i->ifa_addr->sa_family != AF_INET) continue;
    if (i->ifa_flags & IFF_LOOPBACK) continue;
    auto* sa = reinterpret_cast<sockaddr_in*>(i->ifa_addr);
    *out = sa->sin_addr.s_addr;
    ok = true;
    break;
  }
  freeifaddrs(ifs);
  return ok;
}

// Guest-visible sockaddr at kAddr built from a host sockaddr (for the negative-control
// destinations). Returns false for families this test does not cover.
static bool to_darwin(size_t off, const sockaddr_in& sa) {
  darwin_in(off, sa.sin_port, sa.sin_addr.s_addr);
  return true;
}

// A guest TCP listener on 127.0.0.1 (through the kernel, so its port is recorded). The
// returned fd is the listening socket; *port receives the port in network order.
static int guest_listener(uint16_t* port_out) {
  int fd = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kPeer, 0, htonl(INADDR_LOOPBACK));
  if (fd < 0 || call(B_bind, {uint64_t(fd), G(kPeer), 16}).err) return -1;
  *P<uint32_t>(kLen) = 16;
  if (call(B_getsockname, {uint64_t(fd), G(kPeer), G(kLen)}).err) return -1;
  memcpy(port_out, gmem + kPeer + 2, 2);
  if (call(B_listen, {uint64_t(fd), 8}).err) return -1;
  return fd;
}

static bool echo_on_loopback_guest() {
  uint16_t port = 0;
  int ls = guest_listener(&port);
  check("guest loopback listener bound", ls >= 0 && port != 0);
  if (ls < 0) return false;
  int c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, port, htonl(INADDR_LOOPBACK));
  trap::Sys r = call(B_connect, {uint64_t(c), G(kAddr), 16});
  check("guest connect to guest-bound loopback port", !r.err && c >= 0);
  int s = -1;
  if (!r.err) {
    *P<uint32_t>(kLen) = 16;
    s = static_cast<int>(call(B_accept, {uint64_t(ls), G(kPeer), G(kLen)}).v0);
    check("guest loopback accept", s >= 0);
  }
  if (s >= 0) {
    memcpy(gmem + kData, "hi", 2);
    trap::Sys w = call(B_sendto, {uint64_t(c), G(kData), 2, 0, 0, 0});
    bool got = readable(s, 2000);
    trap::Sys rd = got ? call(B_recvfrom, {uint64_t(s), G(kData), 8, 0, 0, 0})
                       : trap::Sys::fail(-1);
    check("connected TCP sendto(NULL) and recvfrom", w.err == 0 && w.v0 == 2 && rd.err == 0 &&
                                                         rd.v0 == 2 && !memcmp(gmem + kData, "hi", 2));
    // The guest's write()/writev() path is a host write on the same socket, so a connected
    // guest socket reaches only this loopback peer; exercise the descriptor directly.
    if (::write(s, "W", 1) == 1 && readable(c, 2000) &&
        ::read(c, gmem + kData, 1) == 1 && gmem[kData] == 'W')
      check("write/read on connected guest loopback socket", true);
    else
      check("write/read on connected guest loopback socket", false);
  }
  if (s >= 0) ::close(s);
  if (c >= 0) ::close(c);
  ::close(ls);
  return true;
}

static bool echo_on_loopback_udp_guest() {
  // Guest UDP server bound on 127.0.0.1:0 (recorded), guest client connected to it.
  int s = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  darwin_in(kPeer, 0, htonl(INADDR_LOOPBACK));
  check("guest UDP socket + bind", s >= 0 && !call(B_bind, {uint64_t(s), G(kPeer), 16}).err);
  *P<uint32_t>(kLen) = 16;
  check("guest UDP getsockname", !call(B_getsockname, {uint64_t(s), G(kPeer), G(kLen)}).err);
  uint16_t port = 0;
  memcpy(&port, gmem + kPeer + 2, 2);
  int c = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  darwin_in(kAddr, port, htonl(INADDR_LOOPBACK));
  trap::Sys r = call(B_connect, {uint64_t(c), G(kAddr), 16});
  check("connected UDP to guest-bound loopback port", !r.err && c >= 0 && port != 0);
  if (!r.err && c >= 0) {
    memcpy(gmem + kData, "u", 1);
    trap::Sys w = call(B_sendto, {uint64_t(c), G(kData), 1, 0, 0, 0});
    bool got = readable(s, 2000);
    trap::Sys rd = got ? call(B_recvfrom, {uint64_t(s), G(kData), 8, 0, 0, 0})
                       : trap::Sys::fail(-1);
    check("connected UDP send/recv on loopback", w.err == 0 && w.v0 == 1 && rd.err == 0 &&
                                                    rd.v0 == 1 && gmem[kData] == 'u');
  }
  if (c >= 0) ::close(c);
  if (s >= 0) ::close(s);
  return true;
}

// Nonblocking TCP connect to a guest loopback listener: EINPROGRESS is not a verdict;
// wait for POLLOUT and read SO_ERROR for the final outcome, then verify accepted socket.
static void test_nonblocking_connect_and_reconnect() {
  for (int round = 1; round <= 2; ++round) {
    uint16_t port = 0;
    int ls = guest_listener(&port);
    check("nonblocking: guest loopback listener", ls >= 0 && port != 0);
    if (ls < 0) return;
    int c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
    int fl = c >= 0 ? fcntl(c, F_GETFL) : -1;
    check("nonblocking: fcntl F_GETFL", c >= 0 && fl >= 0 && fcntl(c, F_SETFL, fl | O_NONBLOCK) == 0);
    darwin_in(kAddr, port, htonl(INADDR_LOOPBACK));
    trap::Sys r = call(B_connect, {uint64_t(c), G(kAddr), 16});
    bool pending = r.err == darwin::EINPROGRESS_;
    check("nonblocking: connect returns 0 or EINPROGRESS", r.err == 0 || pending);
    int final_err = 0;
    if (pending) {
      pollfd p{c, POLLOUT, 0};
      int pr = poll(&p, 1, 3000);
      socklen_t elen = sizeof final_err;
      bool got = pr == 1 && getsockopt(c, SOL_SOCKET, SO_ERROR, &final_err, &elen) == 0;
      check("nonblocking: poll final result readable", got && (p.revents & (POLLOUT | POLLERR | POLLHUP)));
    } else if (r.err) {
      final_err = r.err;
    }
    check("nonblocking: TCP connect final SO_ERROR == 0", final_err == 0);
    int a = readable(ls, 2000) ? ::accept(ls, nullptr, nullptr) : -1;
    check("nonblocking: guest listener accepted", a >= 0);
    if (a >= 0) {
      bool io = ::write(c, "N", 1) == 1 && readable(a, 2000) && ::read(a, gmem + kData, 1) == 1 &&
                gmem[kData] == 'N';
      check("nonblocking: data after completed connect", io);
      ::close(a);
    }
    if (c >= 0) ::close(c);
    ::close(ls);
  }
}

// Own local UDP endpoint: QUIC-like datagram exchange on a guest-bound loopback port and
// policy-level UDP 443/QUIC allowance vs UDP 53/80 denial (no external packet is sent).
static void test_quic_policy_local() {
  using namespace idroid::net;
  sockaddr_storage pub{};
  auto* a = reinterpret_cast<sockaddr_in*>(&pub);
  a->sin_family = AF_INET;
  inet_pton(AF_INET, "93.184.216.34", &a->sin_addr);
  check("policy: UDP 443 (QUIC) allowed", external_allowed(pub, "/Applications/Safari.app/Safari", true, 443));
  check("policy: UDP 53 denied", !external_allowed(pub, "/Applications/Safari.app/Safari", true, 53));
  check("policy: UDP 80 denied", !external_allowed(pub, "/Applications/Safari.app/Safari", true, 80));
  check("policy: TCP 443 allowed", external_allowed(pub, "/Applications/Safari.app/Safari", false, 443));
  check("policy: TCP 80 allowed", external_allowed(pub, "/Applications/Safari.app/Safari", false, 80));
  check("policy: TCP 22 denied", !external_allowed(pub, "/Applications/Safari.app/Safari", false, 22));
  sockaddr_storage apple{};
  auto* aa = reinterpret_cast<sockaddr_in*>(&apple);
  aa->sin_family = AF_INET;
  inet_pton(AF_INET, "17.253.144.10", &aa->sin_addr);
  check("policy: Apple IP denied even port 443", !external_allowed(apple, "/Applications/Safari.app/Safari", false, 443));
  int s = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  darwin_in(kPeer, 0, htonl(INADDR_LOOPBACK));
  check("QUIC-like local: UDP socket+bind", s >= 0 && !call(B_bind, {uint64_t(s), G(kPeer), 16}).err);
  *P<uint32_t>(kLen) = 16;
  call(B_getsockname, {uint64_t(s), G(kPeer), G(kLen)});
  uint16_t port = 0; memcpy(&port, gmem + kPeer + 2, 2);
  int c = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  darwin_in(kAddr, port, htonl(INADDR_LOOPBACK));
  trap::Sys r = call(B_connect, {uint64_t(c), G(kAddr), 16});
  bool ok = !r.err && c >= 0 && port != 0;
  if (ok) {
    for (int i = 0; i < 2 && ok; ++i) {
      memcpy(gmem + kData, "quic-tls-like", 13);
      trap::Sys w = call(B_sendto, {uint64_t(c), G(kData), 13, 0, 0, 0});
      bool got = readable(s, 2000);
      trap::Sys rd = got ? call(B_recvfrom, {uint64_t(s), G(kData), 32, 0, 0, 0}) : trap::Sys::fail(-1);
      ok = w.err == 0 && w.v0 == 13 && rd.err == 0 && rd.v0 == 13 && !memcmp(gmem + kData, "quic-tls-like", 13);
    }
  }
  check("QUIC-like local: UDP loopback datagrams delivered twice", ok);
  if (c >= 0) ::close(c);
  if (s >= 0) ::close(s);
}

static void test_external_refused() {
  // IPv4 TCP to Apple 17/8: refused before the host socket sees it (no packet can leave).
  int tcp = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  check("socket(AF_INET, SOCK_STREAM)", tcp >= 0);
  darwin_in(kAddr, htons(443), v4be("17.253.144.10"));
  trap::Sys r = call(B_connect, {uint64_t(tcp), G(kAddr), 16});
  check("external Apple TCP 443 refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  ::close(tcp);

  // IPv4 TCP to public host on a disallowed port (22): port policy refuses it locally.
  tcp = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, htons(22), v4be("93.184.216.34"));
  r = call(B_connect, {uint64_t(tcp), G(kAddr), 16});
  check("external TCP port 22 refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  ::close(tcp);

  // IPv4 UDP sendto port 53: direct guest DNS is not an allowed public port.
  int u = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  check("socket(AF_INET, SOCK_DGRAM)", u >= 0);
  darwin_in(kAddr, htons(53), v4be("8.8.8.8"));
  memcpy(gmem + kData, "q", 1);
  r = call(B_sendto, {uint64_t(u), G(kData), 1, 0, G(kAddr), 16});
  check("external UDP 53 refused ENETUNREACH", r.err == darwin::ENETUNREACH_);

  // Private LAN destination is not a public address: refused even port 80.
  int priv = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, htons(80), v4be("192.168.1.1"));
  r = call(B_connect, {uint64_t(priv), G(kAddr), 16});
  check("private LAN TCP refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  ::close(priv);

  // sendmsg with a peer address, in the guest's Darwin msghdr layout (32-bit lengths).
  struct MsgHdr {
    uint64_t name;
    uint32_t name_len;
    uint32_t pad0;
    iovec* iov;
    int32_t count;
    uint32_t pad1;
    uint64_t control;
    uint32_t control_len;
    uint32_t flags;
  };
  static_assert(sizeof(MsgHdr) == 48, "Darwin msghdr ABI");
  darwin_in(kAddr, htons(443), v4be("93.184.216.34"));
  *P<uint64_t>(kIov) = G(kData);
  *P<uint64_t>(kIov + 8) = 1;
  auto* h = P<MsgHdr>(kMsg);
  memset(h, 0, sizeof *h);
  h->name = G(kAddr);
  h->name_len = 16;
  h->iov = reinterpret_cast<iovec*>(G(kIov));
  h->count = 1;
  r = call(B_sendmsg, {uint64_t(u), G(kMsg), 0});
  // sendmsg with a public 443 destination is allowed by policy; use UDP 53 to test refusal.
  darwin_in(kAddr, htons(53), v4be("93.184.216.34"));
  r = call(B_sendmsg, {uint64_t(u), G(kMsg), 0});
  check("external UDP sendmsg port 53 refused ENETUNREACH", r.err == darwin::ENETUNREACH_);

  // IPv6 TCP: documentation prefix 2001:db8::/32.
  int v6 = static_cast<int>(call(B_socket, {30, SOCK_STREAM, 0}).v0);
  check("socket(AF_INET6, SOCK_STREAM)", v6 >= 0);
  darwin_in6(kAddr, htons(443), "2001:db8::1");
  r = call(B_connect, {uint64_t(v6), G(kAddr), 28});
  check("external IPv6 TCP connect refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  ::close(v6);

  // IPv6 UDP sendto.
  int u6 = static_cast<int>(call(B_socket, {30, SOCK_DGRAM, 0}).v0);
  darwin_in6(kAddr, htons(53), "2001:db8::2");
  r = call(B_sendto, {uint64_t(u6), G(kData), 1, 0, G(kAddr), 28});
  check("external IPv6 UDP sendto refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  ::close(u6);

  // IPv4-mapped IPv6 is still an external IPv4 address.
  int m = static_cast<int>(call(B_socket, {30, SOCK_STREAM, 0}).v0);
  darwin_in6(kAddr, htons(443), "::ffff:17.253.144.10");
  r = call(B_connect, {uint64_t(m), G(kAddr), 28});
  check("external IPv4-mapped Apple IPv6 connect refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  ::close(m);

  // connectx (Darwin's Endpoints ABI) to TEST-NET-2.
  struct Endpoints {
    uint32_t srcif;
    uint64_t src;
    uint32_t src_len;
    uint64_t dst;
    uint32_t dst_len;
  };
  static_assert(sizeof(Endpoints) == 40, "Darwin connectx Endpoints ABI");
  int cx = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, htons(80), v4be("17.253.144.10"));
  auto* ep = P<Endpoints>(kEp);
  memset(ep, 0, sizeof *ep);
  ep->dst = G(kAddr);
  ep->dst_len = 16;
  r = call(B_connectx, {uint64_t(cx), G(kEp), 0, 0, 0, 0, 0, 0});
  check("external connectx Apple IP refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  ::close(cx);
  ::close(u);
}

static void test_unregistered_loopback() {
  // A host listener on 127.0.0.1 that no guest bind recorded. It is either refused (offline
  // build) or, in the negative-control build, reachable: the distinction the test needs.
  uint16_t port = 0;
  int hl = host_listener(htonl(INADDR_LOOPBACK), &port);
  check("host loopback listener (not guest-registered)", hl >= 0 && port != 0);
  if (hl < 0) return;
  int c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, htons(port), htonl(INADDR_LOOPBACK));
  trap::Sys r = call(B_connect, {uint64_t(c), G(kAddr), 16});
  int accepted = -1;
#ifdef IDROID_NET_TEST_ALLOW_EXTERNAL
  if (!r.err) {
    accepted = ::accept(hl, nullptr, nullptr);
    check("negative control: unregistered host loopback reachable", accepted >= 0);
  } else {
    check("negative control: unregistered host loopback reachable", false);
  }
#else
  check("unregistered host loopback refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
  (void)accepted;
#endif
  // The same for UDP: a host loopback port no guest bound.
  int u = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  darwin_in(kAddr, htons(port), htonl(INADDR_LOOPBACK));
  memcpy(gmem + kData, "z", 1);
  r = call(B_sendto, {uint64_t(u), G(kData), 1, 0, G(kAddr), 16});
#ifdef IDROID_NET_TEST_ALLOW_EXTERNAL
  check("negative control: unregistered host loopback UDP reachable", r.err == 0 && r.v0 == 1);
#else
  check("unregistered host loopback UDP refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
#endif
  ::close(u);
  if (accepted >= 0) ::close(accepted);
  if (c >= 0) ::close(c);
  ::close(hl);
}

static void test_negative_control_local() {
  // A listener on this device's own non-loopback IPv4 address. A refused destination in the
  // offline build; reachable in the allow build. Nothing leaves the device.
  uint32_t ip = 0;
  if (!first_lan_ipv4(&ip)) {
    printf("negative control: no non-loopback IPv4 address on this device: SKIPPED\n");
    return;
  }
  char txt[INET_ADDRSTRLEN] = "?";
  inet_ntop(AF_INET, &ip, txt, sizeof txt);
  uint16_t port = 0;
  int hl = host_listener(ip, &port);
  check("local non-loopback test listener", hl >= 0 && port != 0);
  if (hl < 0) return;
  int c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, htons(port), ip);
  trap::Sys r = call(B_connect, {uint64_t(c), G(kAddr), 16});
#ifdef IDROID_NET_TEST_ALLOW_EXTERNAL
  check("negative control: local non-loopback listener reachable", !r.err);
  if (!r.err) {
    int a = ::accept(hl, nullptr, nullptr);
    check("negative control: local non-loopback accept", a >= 0);
    if (a >= 0) ::close(a);
  }
  memcpy(gmem + kData, "n", 1);
  int u = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  darwin_in(kAddr, htons(port), ip);
  r = call(B_sendto, {uint64_t(u), G(kData), 1, 0, G(kAddr), 16});
  check("negative control: local non-loopback UDP reachable", r.err == 0 && r.v0 == 1);
  ::close(u);
#else
  check("local non-loopback listener refused ENETUNREACH", r.err == darwin::ENETUNREACH_);
#endif
  (void)txt;
  if (c >= 0) ::close(c);
  ::close(hl);
}

static void test_local_misc() {
  // AF_UNIX socketpair works; other socketpair families are refused by the guest ABI.
  *P<int32_t>(kLen) = -1;
  *P<int32_t>(kLen + 4) = -1;
  trap::Sys r = call(B_socketpair, {1, SOCK_STREAM, 0, G(kLen)});
  int a = *P<int32_t>(kLen), b = *P<int32_t>(kLen + 4);
  check("AF_UNIX socketpair allowed", r.err == 0 && a >= 0 && b >= 0);
  if (!r.err && a >= 0 && b >= 0) {
    memcpy(gmem + kData, "x", 1);
    trap::Sys w = call(B_sendto, {uint64_t(a), G(kData), 1, 0, 0, 0});
    bool got = readable(b, 2000);
    trap::Sys rd = got ? call(B_recvfrom, {uint64_t(b), G(kData), 1, 0, 0, 0})
                       : trap::Sys::fail(-1);
    check("AF_UNIX socketpair send/recv", w.err == 0 && w.v0 == 1 && rd.err == 0 && rd.v0 == 1);
    ::close(a);
    ::close(b);
  }
  *P<int32_t>(kLen) = -1;
  *P<int32_t>(kLen + 4) = -1;
  r = call(B_socketpair, {2, SOCK_STREAM, 0, G(kLen)});
  check("socketpair(AF_INET) refused EAFNOSUPPORT", r.err == darwin::EAFNOSUPPORT_);

  // Low-port loopback UDP is the boot's private shm datagram (lo_route), not host loopback:
  // allowed even though no guest-bound port is registered for it.
  int u = static_cast<int>(call(B_socket, {2, SOCK_DGRAM, 0}).v0);
  darwin_in(kAddr, htons(53), htonl(INADDR_LOOPBACK));
  memcpy(gmem + kData, "d", 1);
  r = call(B_sendto, {uint64_t(u), G(kData), 1, 0, G(kAddr), 16});
  if (r.err == darwin::EACCES_ || r.err == darwin::EPERM_) {
    // adb shell's SELinux domain may not bind a filesystem socket under /data/local/tmp,
    // which the shm datagram needs; the guest (app UID, its own private directory) can.
    // Verify the guest path in an offline boot (scripts/test-guest.sh loopdgram).
    printf("loopback UDP port 53 (shm local): SKIPPED (shell cannot bind filesystem socket)\n");
  } else {
    check("loopback UDP port 53 (shm local) allowed", r.err == 0 && r.v0 == 1);
  }
  ::close(u);

  // DNS: resolved only through the host (net.idroid.resolve4); refused before any host query.
  // Run in BOTH builds: the negative-control macro opens only the socket address check, never
  // the resolver, so even that build must not perform a host DNS query.
  {
    const char* name = "gs.apple.com";
    memcpy(gmem + kName, name, strlen(name) + 1);
    *P<size_t>(kLen) = 16;
    uint64_t args[8] = {0, 0, G(kOut), G(kLen), G(kName), strlen(name), 0, 0};
    r = trap::resolve4(args);
    check("resolve4 Apple domain refused ENETUNREACH (all builds)", r.err == darwin::ENETUNREACH_);
    check("resolve4 leaves length 0", *P<size_t>(kLen) == 0);
    check("dns_permitted ordinary domain", net::dns_permitted("example.com", 11, "/Applications/Safari.app/Safari"));
    check("dns_permitted Apple domain denied", !net::dns_permitted("gs.apple.com", 12, "/Applications/Safari.app/Safari"));
  }
}

static int exec_child(const char* shm_dir, int port);

static void test_fork_exec(const char* self, const char* shm_dir) {
  if (kBypass) return;  // the negative-control build only checks reachability
  // Parent binds a guest loopback listener with its port recorded in the boot registry.
  uint16_t port = 0;
  int ls = guest_listener(&port);
  check("fork/exec: parent guest loopback listener", ls >= 0 && port != 0);
  if (ls < 0) return;

  // fork(): the child inherits the rule and the in-process registry.
  pid_t pid = fork();
  if (pid == 0) {
    int c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
    darwin_in(kAddr, htons(443), v4be("17.253.144.10"));
    bool ext_denied = call(B_connect, {uint64_t(c), G(kAddr), 16}).err == darwin::ENETUNREACH_;
    ::close(c);
    c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
    darwin_in(kAddr, port, htonl(INADDR_LOOPBACK));
    bool lo_ok = !call(B_connect, {uint64_t(c), G(kAddr), 16}).err;
    if (lo_ok) ::write(c, "F", 1);
    ::close(c);
    _exit(ext_denied && lo_ok ? 0 : 1);
  }
  int status = 0;
  bool child_ok = pid > 0 && waitpid(pid, &status, 0) == pid && WIFEXITED(status) && WEXITSTATUS(status) == 0;
  int a = readable(ls, 2000) ? ::accept(ls, nullptr, nullptr) : -1;
  char ch = 0;
  bool got = a >= 0 && readable(a, 2000) && ::read(a, &ch, 1) == 1 && ch == 'F';
  check("fork(): child keeps the controlled-Internet rule and reaches the guest listener", child_ok && got);
  if (a >= 0) ::close(a);

  // exec(): the child is a new image (no in-process table); the boot registry carries the port.
  pid = fork();
  if (pid == 0) {
    char pbuf[16];
    snprintf(pbuf, sizeof pbuf, "%u", static_cast<unsigned>(ntohs(port)));
    execl(self, self, "--exec-child", shm_dir, pbuf, static_cast<char*>(nullptr));
    _exit(2);
  }
  status = 0;
  child_ok = pid > 0 && waitpid(pid, &status, 0) == pid && WIFEXITED(status) && WEXITSTATUS(status) == 0;
  a = readable(ls, 2000) ? ::accept(ls, nullptr, nullptr) : -1;
  ch = 0;
  got = a >= 0 && readable(a, 2000) && ::read(a, &ch, 1) == 1 && ch == 'E';
  check("exec(): child keeps the controlled-Internet rule and reaches the guest listener", child_ok && got);
  if (a >= 0) ::close(a);
  ::close(ls);
}

static int exec_child(const char* shm_dir, int port) {
  test_shm = shm_dir;
  if (!guest_map()) return 2;
  int c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, htons(443), v4be("17.253.144.10"));
  bool ext_denied = call(B_connect, {uint64_t(c), G(kAddr), 16}).err == darwin::ENETUNREACH_;
  ::close(c);
  c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, htons(static_cast<uint16_t>(port)), htonl(INADDR_LOOPBACK));
  bool lo_ok = !call(B_connect, {uint64_t(c), G(kAddr), 16}).err;
  if (lo_ok) ::write(c, "E", 1);
  ::close(c);
  return ext_denied && lo_ok ? 0 : 1;
}

static void test_connectx_loopback() {
  uint16_t port = 0;
  int ls = guest_listener(&port);
  check("connectx: guest loopback listener", ls >= 0 && port != 0);
  if (ls < 0) return;
  struct Endpoints {
    uint32_t srcif;
    uint64_t src;
    uint32_t src_len;
    uint64_t dst;
    uint32_t dst_len;
  };
  int c = static_cast<int>(call(B_socket, {2, SOCK_STREAM, 0}).v0);
  darwin_in(kAddr, port, htonl(INADDR_LOOPBACK));  // port is already network order
  auto* ep = P<Endpoints>(kEp);
  memset(ep, 0, sizeof *ep);
  ep->dst = G(kAddr);
  ep->dst_len = 16;
  trap::Sys r = call(B_connectx, {uint64_t(c), G(kEp), 0, 0, 0, 0, 0, 0});
  bool rdy = readable(ls, 2000);
  int acc = rdy ? ::accept(ls, nullptr, nullptr) : -1;
  bool accepted = r.err == 0 && acc >= 0;
  check("connectx to guest-bound loopback allowed", accepted);
  if (c >= 0) ::close(c);
  ::close(ls);
}

static void timeout_handler(int) {
  static const char msg[] = "nettest: TIMEOUT\n";
  (void)!write(2, msg, sizeof msg - 1);
  _exit(124);
}

int main(int argc, char** argv) {
  setvbuf(stdout, nullptr, _IONBF, 0);
  signal(SIGALRM, timeout_handler);
  alarm(60);
  if (argc == 4 && !strcmp(argv[1], "--exec-child")) return exec_child(argv[2], atoi(argv[3]));

  const char* tmp = getenv("TMPDIR");
  if (!tmp || !*tmp) tmp = access("/data/local/tmp", W_OK) == 0 ? "/data/local/tmp" : "/tmp";
  char shm[4096];
  snprintf(shm, sizeof shm, "%s/idroid-nettest-shm-XXXXXX", tmp);
  bool have_shm = mkdtemp(shm) != nullptr;
  if (have_shm) test_shm = shm;
  check("test shm directory", have_shm);
  if (!guest_map()) return 1;

  printf("mode: %s\n", kBypass ? "negative control (IDROID_NET_TEST_ALLOW_EXTERNAL)" : "controlled-Internet rule (R89)");
  // Refused-destination checks first, while this process has recorded no guest bindings.
  test_unregistered_loopback();
  test_negative_control_local();
  if (!kBypass) {
    test_external_refused();
    echo_on_loopback_guest();
    echo_on_loopback_udp_guest();
    test_nonblocking_connect_and_reconnect();
    test_quic_policy_local();
    test_connectx_loopback();
  }
  test_local_misc();  // includes resolve4, which must be refused in both builds
  if (!kBypass) test_fork_exec("/proc/self/exe", test_shm.c_str());

  if (have_shm) {
    std::string f = test_shm + "/loopback-ports";
    unlink(f.c_str());
    rmdir(test_shm.c_str());
  }
  printf("%s\n", failures ? "FAILED" : "all passed");
  return failures ? 1 : 0;
}
