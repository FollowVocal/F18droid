// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: verifies the transport/cost flags contract between NetworkLink and bsd_if.
// No device, Wi-Fi, Bluetooth or cellular hardware is used.
#include <cassert>
#include <cstdio>
#include "../../kernel/network_route.h"

int main() {
  using namespace idroid::trap;
  NetworkRoute r;
  assert(!r.routed());
  r.addr = 0x0100007f;
  assert(r.routed());
  r.flags = 4 | 32 | 2;  // transport known, cost known, unmetered, Wi-Fi
  assert(r.functional_type() == 3);
  assert(!r.expensive());
  assert(r.media(true) == 0x80);
  assert(r.media(false) == 0x20);
  r.flags = 4 | 32 | 64 | 8;  // cellular, metered
  assert(r.functional_type() == 5);
  assert(r.expensive());
  assert(r.media(true) == 0x20);  // keep Wi-Fi control plane only for non-cellular data path
  r.flags = 4 | 32 | 16;  // wired
  assert(r.functional_type() == 2);
  r.flags = 4 | 32;  // transport known but VPN/ambiguous
  assert(r.functional_type() == 0);
  r.flags = 0;  // legacy record without transport bits
  assert(r.functional_type() == 0);
  assert(!r.expensive());
  puts("networkroutetest: ok (MOCK)");
  return 0;
}
