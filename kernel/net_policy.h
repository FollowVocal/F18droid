// SPDX-License-Identifier: GPL-3.0-or-later

// The guest's outbound-network policy (R88, controlled Internet access).
//
// The project owner approved restoring ordinary Internet access for Safari, normal web
// browsing, third-party downloads and third-party app networking while continuing to deny
// Apple's proprietary online services. The policy is enforced in this kernel, where every
// guest socket and the host-side resolver pass, and is intentionally layered and auditable:
//
//   1. Domain screen: the kernel resolver refuses Apple service domains as well as the
//      daemons listed below; direct guest UDP/TCP DNS (port 53) is not an allowed Internet
//      port, so a guest cannot bypass the resolver with its own DNS packets.
//   2. Address screen: connect/sendto/sendmsg refuse Apple-owned IPv4/IPv6 prefixes and all
//      non-public ranges (LAN, link-local, CGNAT, multicast, documentation/reserved), so a
//      domain allow with an Apple CDN address is still refused.
//   3. Process screen: known Apple online-service daemons are denied all external egress
//      and host resolution even when they bypass the kernel resolver path.
//   4. Port scope: only TCP 80/443 and UDP 443 (QUIC) are allowed to public Internet
//      addresses. Local loopback keeps the existing per-boot guest-port registry and
//      private low-port UDP mapping; AF_UNIX/Mach/XPC/shared memory are untouched.
//
// This is a controlled, auditable boundary, not a claim of mathematical completeness:
// Apple can add new prefixes/domains or rename daemons, and a third-party app can hardcode
// an unlisted endpoint. The denials are logged by bsd_net.cpp for review. Apple activation,
// authentication, iCloud, App Store, APNs, Find My, device enrollment and cloud MDM remain
// prohibited and no security/trust/authentication semantics are changed.
#pragma once

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>

#include <cctype>
#include <cstddef>
#include <cstring>

namespace idroid::net {

// True when the peer is this device itself: 127.0.0.0/8, ::1, or the former mapped into IPv6.
// Non-Internet sockets (AF_UNIX, PF_SYSTEM, ...) are local by definition.
inline bool loopback(const sockaddr_storage& ss) {
  if (ss.ss_family == AF_INET)
    return (ntohl(reinterpret_cast<const sockaddr_in&>(ss).sin_addr.s_addr) >> 24) == 127;
  if (ss.ss_family == AF_INET6) {
    const in6_addr& a6 = reinterpret_cast<const sockaddr_in6&>(ss).sin6_addr;
    return IN6_IS_ADDR_LOOPBACK(&a6) || (IN6_IS_ADDR_V4MAPPED(&a6) && a6.s6_addr[12] == 127);
  }
  return true;
}

inline bool suffix_ci(const char* s, size_t n, const char* suffix) {
  size_t l = std::strlen(suffix);
  if (n != l && !(n > l && s[n - l - 1] == '.')) return false;
  const char* p = s + (n - l);
  for (size_t i = 0; i < l; ++i)
    if (std::tolower(static_cast<unsigned char>(p[i])) != suffix[i]) return false;
  return true;
}

// Apple proprietary online-service domains (activation, Apple Account/GSX, iCloud, App Store,
// APNs, Find My, device enrollment, cloud MDM and Apple media/CDN endpoints used by them).
inline bool apple_domain(const char* name, size_t len) {
  if (!name || !len) return false;
  while (len && name[len - 1] == '.') --len;
  static const char* const kDenied[] = {
      "apple.com", "apple.com.cn", "icloud.com", "icloud-content.com", "apple-cloudkit.com",
      "mzstatic.com", "itunes.com", "appstore.com", "me.com", "aaplimg.com", "cdn-apple.com",
      "apple-dns.net", "apple-mapkit.com", "apple.news", "push-apple.com.akadns.net",
      "courier-push-apple.com.akadns.net",
  };
  for (const char* d : kDenied)
    if (suffix_ci(name, len, d)) return true;
  return false;
}

// Apple online-service daemons. Local IPC/Mach/XPC stays available; only their external
// network and host name resolution are denied. Trust/signing/authentication services are not
// modified; these names are the ones that contact Apple's online services.
inline bool apple_process(const char* path) {
  if (!path || !*path) return false;
  const char* base = std::strrchr(path, '/');
  base = base ? base + 1 : path;
  static const char* const kDenied[] = {
      "aosd", "akd", "appleaccountd", "accountsd", "cloudd", "bird", "appstored",
      "storedownloadd", "amsaccountsd", "itunesstored", "apsd", "identityservicesd",
      "findmydeviced", "fmfd", "fmflocatord", "gdmf", "mdmd", "mdmclient", "dmd",
      "escrowd", "softwareupdated", "mobileassetd", "ckd",
  };
  for (const char* d : kDenied)
    if (!std::strcmp(base, d)) return true;
  return false;
}

inline bool apple_ipv4(uint32_t ip_host_order) {
  if ((ip_host_order >> 24) == 17) return true;  // 17.0.0.0/8 (Apple Inc., AS714)
  return false;
}

inline bool apple_ipv6(const in6_addr& a) {
  // An IPv4-mapped Apple address stays Apple: check the embedded IPv4 (§3.2 address screen).
  if (IN6_IS_ADDR_V4MAPPED(&a)) {
    uint32_t v4;
    std::memcpy(&v4, a.s6_addr + 12, 4);
    return apple_ipv4(ntohl(v4));
  }
  // 2620:149::/32, 2a01:b740::/32, 2a01:b747::/32 (Apple announced IPv6 prefixes).
  if (a.s6_addr[0] == 0x26 && a.s6_addr[1] == 0x20 && a.s6_addr[2] == 0x01 &&
      a.s6_addr[3] == 0x49) return true;
  if (a.s6_addr[0] == 0x2a && a.s6_addr[1] == 0x01 && a.s6_addr[2] == 0xb7 &&
      (a.s6_addr[3] == 0x40 || a.s6_addr[3] == 0x47)) return true;
  return false;
}

// Only globally routable unicast addresses are eligible for external egress.
inline bool public_ipv4(uint32_t ip) {
  uint8_t a = ip >> 24, b = (ip >> 16) & 0xff, c = (ip >> 8) & 0xff;
  if (a == 0 || a == 10 || a == 127) return false;
  if (a == 100 && b >= 64 && b <= 127) return false;      // 100.64.0.0/10 CGNAT
  if (a == 169 && b == 254) return false;                  // link-local
  if (a == 172 && b >= 16 && b <= 31) return false;        // private
  if (a == 192 && b == 0 && c == 0) return false;          // 192.0.0.0/24 IETF assignments
  if (a == 192 && b == 0 && c == 2) return false;          // 192.0.2.0/24 TEST-NET-1
  if (a == 192 && b == 88 && c == 99) return false;        // 192.88.99.0/24 6to4 relay
  if (a == 192 && b == 168) return false;                  // private
  if (a == 198 && (b == 18 || b == 19)) return false;      // 198.18.0.0/15 benchmarking
  if (a == 198 && b == 51 && c == 100) return false;       // 198.51.100.0/24 TEST-NET-2
  if (a == 203 && b == 0 && c == 113) return false;        // 203.0.113.0/24 TEST-NET-3
  if (a >= 224) return false;                              // multicast/reserved/broadcast
  return true;
}

inline bool public_ipv6(const in6_addr& a) {
  if (IN6_IS_ADDR_UNSPECIFIED(&a) || IN6_IS_ADDR_LOOPBACK(&a)) return false;
  if (IN6_IS_ADDR_V4MAPPED(&a)) {
    uint32_t v4;
    std::memcpy(&v4, a.s6_addr + 12, 4);
    return public_ipv4(ntohl(v4));
  }
  if ((a.s6_addr[0] & 0xfe) == 0xfc) return false;          // fc00::/7 ULA
  if (a.s6_addr[0] == 0xfe && (a.s6_addr[1] & 0xc0) == 0x80) return false;  // fe80::/10
  if (a.s6_addr[0] == 0xff) return false;                  // multicast
  if (a.s6_addr[0] == 0x20 && a.s6_addr[1] == 0x01 &&
      a.s6_addr[2] == 0x0d && a.s6_addr[3] == 0xb8) return false;  // 2001:db8::/32
  return true;
}

inline bool apple_ip(const sockaddr_storage& ss) {
  if (ss.ss_family == AF_INET)
    return apple_ipv4(ntohl(reinterpret_cast<const sockaddr_in&>(ss).sin_addr.s_addr));
  if (ss.ss_family == AF_INET6)
    return apple_ipv6(reinterpret_cast<const sockaddr_in6&>(ss).sin6_addr);
  return false;
}

inline bool public_ip(const sockaddr_storage& ss) {
  if (ss.ss_family == AF_INET)
    return public_ipv4(ntohl(reinterpret_cast<const sockaddr_in&>(ss).sin_addr.s_addr));
  if (ss.ss_family == AF_INET6)
    return public_ipv6(reinterpret_cast<const sockaddr_in6&>(ss).sin6_addr);
  return false;
}

// Host-side name resolution is permitted only for non-Apple domains and non-Apple daemons.
// bsd_net.cpp calls this before Android dnsproxyd or the UDP fallback is touched.
inline bool dns_permitted(const char* name, size_t len, const char* exe) {
  if (apple_process(exe)) return false;
  if (apple_domain(name, len)) return false;
  return true;
}

// Destination policy past the loopback/local gate. `udp` is SO_TYPE == SOCK_DGRAM.
inline bool external_allowed(const sockaddr_storage& ss, const char* exe, bool udp, uint16_t port) {
  if (apple_process(exe)) return false;
  if (apple_ip(ss)) return false;
  if (!public_ip(ss)) return false;
  if (!port) return false;
  if (udp) return port == 443;
  return port == 80 || port == 443;
}

inline bool egress_allowed(const sockaddr_storage& ss) {
  return ss.ss_family == AF_INET || ss.ss_family == AF_INET6;
}

}  // namespace idroid::net
