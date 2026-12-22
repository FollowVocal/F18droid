// SPDX-License-Identifier: GPL-3.0-or-later
#include "hci_fail_closed.hpp"

#include <cstdio>

namespace idroid::experimental::hci {
namespace {
constexpr uint16_t kHciReset = 0x0c03;
constexpr uint16_t kVendorUnknown[] = {0xfe29, 0xff2a, 0xfc01, 0xfce2, 0xfe37, 0xfe3b};
}

bool is_unknown_vendor_opcode(uint16_t opcode) {
  for (uint16_t x : kVendorUnknown)
    if (opcode == x) return true;
  return false;
}

HciDecision decide_hci_command(uint16_t opcode, uint8_t parameter_len,
                               bool hci_reset_permission) {
  HciDecision d;
  d.opcode = opcode;
  d.fail_closed = true;
  d.fabricates_success = false;
  d.retry_allowed = false;
  if (opcode == kHciReset) {
    if (hci_reset_permission && parameter_len == 0) {
      d.allowed = true;
      d.fail_closed = false;
      d.reset_only_policy = true;
      // Policy allows the reset-only step, but this offline build does not
      // execute a controller or synthesize a Command Complete event.
      d.reason = "hci_reset_only_policy_no_hardware_execution";
      return d;
    }
    d.reason = "hci_reset_permission_or_length_invalid";
    return d;
  }
  if (is_unknown_vendor_opcode(opcode)) {
    char buf[48];
    std::snprintf(buf, sizeof buf, "unknown_vendor_0x%04x", static_cast<unsigned>(opcode));
    d.reason = buf;
    return d;
  }
  d.reason = "unknown_or_unscoped_hci_command";
  return d;
}

}  // namespace idroid::experimental::hci