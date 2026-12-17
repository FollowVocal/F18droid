// SPDX-License-Identifier: GPL-3.0-or-later
// Host unit test for the R88 controlled-Internet policy in kernel/net_policy.h.
#include <arpa/inet.h>
#include <cstdio>
#include <cstring>

#include "../../kernel/net_policy.h"

static int fails = 0, checks = 0;
static void check(const char* name, bool ok) {
  ++checks;
  if (!ok) { ++fails; printf("FAIL %s\n", name); }
}
static bool dom(const char* s) { return idroid::net::apple_domain(s, std::strlen(s)); }
static sockaddr_storage v4(const char* s, uint16_t port = 443) {
  sockaddr_storage ss{};
  auto* a = reinterpret_cast<sockaddr_in*>(&ss);
  a->sin_family = AF_INET; a->sin_port = htons(port);
  inet_pton(AF_INET, s, &a->sin_addr);
  return ss;
}
static sockaddr_storage v6(const char* s, uint16_t port = 443) {
  sockaddr_storage ss{};
  auto* a = reinterpret_cast<sockaddr_in6*>(&ss);
  a->sin6_family = AF_INET6; a->sin6_port = htons(port);
  inet_pton(AF_INET6, s, &a->sin6_addr);
  return ss;
}
int main() {
  using namespace idroid::net;
  check("apple domain exact", dom("apple.com"));
  check("apple domain sub", dom("gs.apple.com"));
  check("apple domain case/dot", dom("GDMF.APPLE.COM."));
  check("icloud domain", dom("p01-content.icloud.com"));
  check("appstore cdn", dom("is1-ssl.mzstatic.com"));
  check("not apple domain", !dom("example.com"));
  check("not apple suffix trick", !dom("notapple.com"));
  check("process apple", apple_process("/usr/libexec/apsd"));
  check("process not apple", !apple_process("/Applications/Safari.app/Safari"));
  check("apple v4 block", apple_ip(v4("17.253.144.10")));
  check("apple v6 block", apple_ip(v6("2620:149:1::1")));
  check("public v4 allowed 443", external_allowed(v4("93.184.216.34", 443), "/Applications/Safari.app/Safari", false, 443));
  check("public v4 allowed 80", external_allowed(v4("93.184.216.34", 80), "/Applications/Safari.app/Safari", false, 80));
  check("udp 443 allowed", external_allowed(v4("93.184.216.34", 443), "/Applications/Safari.app/Safari", true, 443));
  check("udp 80 denied", !external_allowed(v4("93.184.216.34", 80), "/Applications/Safari.app/Safari", true, 80));
  check("tcp 22 denied", !external_allowed(v4("93.184.216.34", 22), "/Applications/Safari.app/Safari", false, 22));
  check("dns port 53 denied", !external_allowed(v4("8.8.8.8", 53), "/Applications/Safari.app/Safari", true, 53));
  check("apple ip denied port443", !external_allowed(v4("17.253.144.10", 443), "/Applications/Safari.app/Safari", false, 443));
  check("private ip denied", !external_allowed(v4("192.168.1.1", 80), "/Applications/Safari.app/Safari", false, 80));
  check("cgnat denied", !external_allowed(v4("100.64.1.1", 80), "/Applications/Safari.app/Safari", false, 80));
  check("apple process external denied", !external_allowed(v4("93.184.216.34", 443), "/usr/libexec/apsd", false, 443));
  check("apple process DNS denied", !dns_permitted("example.com", std::strlen("example.com"), "/usr/libexec/apsd"));
  check("apple domain DNS denied", !dns_permitted("gs.apple.com", std::strlen("gs.apple.com"), "/Applications/Safari.app/Safari"));
  check("public DNS allowed", dns_permitted("example.com", std::strlen("example.com"), "/Applications/Safari.app/Safari"));
  check("loopback classified", loopback(v4("127.0.0.1", 8080)));

  // R89: domain normalization and suffix boundaries.
  check("domain trailing dot", !dom("example.com."));
  check("domain many trailing dots", dom("apple.com..."));
  check("domain mixed case sub", dom("P01-CONTENT.ICLOUD.COM"));
  check("domain empty", !dom(""));
  check("domain dot only", !dom("."));
  check("domain partial suffix not apple", !dom("xapple.com"));
  check("domain prefix not apple", !dom("apple.com.evil.example"));
  check("domain apple.com.cn sub", dom("gs.apple.com.cn"));
  check("domain akadns push", dom("1-courier.push-apple.com.akadns.net"));
  check("domain not akadns sibling", !dom("push-apple.com.akadns.net.example"));
  check("domain length-limited", !idroid::net::apple_domain("apple.com", 5));
  check("process basename only", !apple_process("/opt/apsd/helper"));
  check("process exact basename", apple_process("apsd"));
  check("process cloudd", apple_process("/usr/libexec/cloudd"));
  check("process ckd denied", apple_process("/usr/libexec/ckd"));
  // R89: IPv4/IPv6 prefix boundaries.
  check("v4 apple first 17.0.0.0", apple_ipv4((17u << 24)));
  check("v4 apple last 17.255.255.255", apple_ipv4((17u << 24) | 0xffffff));
  check("v4 just below apple", !apple_ipv4((16u << 24) | 0xffffff));
  check("v4 just above apple", !apple_ipv4(18u << 24));
  check("v6 apple 2620:149::", apple_ip(v6("2620:149::1")));
  check("v6 just below apple", !apple_ip(v6("2620:148:ffff::1")));
  check("v6 apple 2a01:b740::", apple_ip(v6("2a01:b740::1")));
  check("v6 apple 2a01:b747::", apple_ip(v6("2a01:b747::1")));
  check("v6 not apple 2a01:b741::", !apple_ip(v6("2a01:b741::1")));
  check("public v4 192.0.0.0 denied", !public_ipv4((192u << 24)));
  check("public v4 8.8.8.8", public_ipv4((8u<<24)|(8u<<16)|(8u<<8)|8u));
  check("public v4 0.0.0.0 denied", !public_ipv4(0));
  check("public v4 10.0.0.1 denied", !public_ipv4((10u<<24)|1));
  check("public v4 172.16.0.1 denied", !public_ipv4((172u<<24)|(16u<<16)|1));
  check("public v4 172.31.255.255 denied", !public_ipv4((172u<<24)|(31u<<16)|0xffff));
  check("public v4 172.32.0.1 allowed", public_ipv4((172u<<24)|(32u<<16)|1));
  check("public v4 cgnat 100.64.0.1 denied", !public_ipv4((100u<<24)|(64u<<16)|1));
  check("public v4 cgnat end denied", !public_ipv4(0x647fffffu));
  check("public v4 100.128.0.1 allowed", public_ipv4((100u<<24)|(128u<<16)|1));
  check("public v4 link-local denied", !public_ipv4((169u<<24)|(254u<<16)|1));
  check("public v4 multicast denied", !public_ipv4(0xef000001u));
  check("public v6 global allowed", public_ip(v6("2606:4700:4700::1111")));
  check("public v6 ULA denied", !public_ip(v6("fd00::1")));
  check("public v6 link-local denied", !public_ip(v6("fe80::1")));
  check("public v6 multicast denied", !public_ip(v6("ff02::1")));
  check("public v6 docs denied", !public_ip(v6("2001:db8::1")));
  check("public v6 v4mapped public", public_ip(v6("::ffff:8.8.8.8")));
  check("public v6 v4mapped apple classified public", public_ip(v6("::ffff:17.253.144.10")));
  check("external v4mapped apple denied", !external_allowed(v6("::ffff:17.253.144.10",443), "/Applications/Safari.app/Safari", false, 443));
  // R89: TCP/UDP policy matrix for ordinary vs Apple destinations.
  check("tcp 443 public allowed", external_allowed(v4("93.184.216.34",443), "/Applications/Safari.app/Safari", false, 443));
  check("tcp 80 public allowed", external_allowed(v4("93.184.216.34",80), "/Applications/Safari.app/Safari", false, 80));
  check("udp 443 public allowed", external_allowed(v4("93.184.216.34",443), "/Applications/Safari.app/Safari", true, 443));
  check("tcp 53 public denied", !external_allowed(v4("8.8.8.8",53), "/Applications/Safari.app/Safari", false, 53));
  check("udp 53 public denied", !external_allowed(v4("8.8.8.8",53), "/Applications/Safari.app/Safari", true, 53));
  check("udp 80 public denied", !external_allowed(v4("93.184.216.34",80), "/Applications/Safari.app/Safari", true, 80));
  check("tcp 8443 public denied", !external_allowed(v4("93.184.216.34",8443), "/Applications/Safari.app/Safari", false, 8443));
  check("port 0 denied", !external_allowed(v4("93.184.216.34",0), "/Applications/Safari.app/Safari", false, 0));
  check("apple domain uppercase DNS denied", !dns_permitted("A.B.APPLE.COM.", std::strlen("A.B.APPLE.COM."), "/Applications/Safari.app/Safari"));
  check("ordinary domain DNS allowed", dns_permitted("www.baidu.com", 13, "/Applications/Safari.app/Safari"));
  check("apple process ordinary domain denied", !dns_permitted("www.baidu.com", 13, "/usr/libexec/cloudd"));
  check("loopback v4mapped classified", loopback(v6("::ffff:127.0.0.1")));
  check("loopback ::1 classified", loopback(v6("::1")));
  check("non-loopback 10.0.0.1", !loopback(v4("10.0.0.1")));

  // R90 policy: reserved/documentation IPv4 ranges are not public Internet.
  check("public v4 TEST-NET-1 denied", !public_ipv4(0xc0000201u));
  check("public v4 TEST-NET-1 end denied", !public_ipv4(0xc00002ffu));
  check("public v4 TEST-NET-2 denied", !public_ipv4(0xc6336401u));
  check("public v4 TEST-NET-3 denied", !public_ipv4(0xcb007101u));
  check("public v4 192.0.0.0/24 denied", !public_ipv4(0xc0000001u));
  check("public v4 192.88.99.0/24 denied", !public_ipv4(0xc0586301u));
  check("public v4 198.18.0.0/15 denied", !public_ipv4(0xc6120001u));
  check("public v4 198.19.255.255 denied", !public_ipv4(0xc613ffffu));
  check("public v4 198.20.0.1 allowed", public_ipv4(0xc6140001u));
  check("public v4 TEST-NET-1 external denied", !external_allowed(v4("192.0.2.1",80), "/Applications/Safari.app/Safari", false, 80));
  check("public v4 TEST-NET-3 external denied", !external_allowed(v4("203.0.113.1",443), "/Applications/Safari.app/Safari", false, 443));
  check("public v6 upstream doc still denied", !public_ip(v6("2001:db8::1")));
  printf("netguardtest: %d checks, %d failures\n", checks, fails);
  return fails ? 1 : 0;
}
