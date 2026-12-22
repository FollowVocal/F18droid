// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 fail-closed HCI / vendor command policy. Unknown never succeeds.
#pragma once
#include <cstdint>
#include <string>

namespace idroid::experimental::hci {

struct HciDecision {
  bool allowed = false;
  bool fail_closed = true;
  bool fabricates_success = false;
  bool retry_allowed = false;
  bool reset_only_policy = false;
  uint16_t opcode = 0;
  std::string reason;
};

// HCI_Reset is the only policy-scoped command; even it does not claim that a
// real controller executed. Everything outside the minimal scope fails closed.
HciDecision decide_hci_command(uint16_t opcode, uint8_t parameter_len,
                               bool hci_reset_permission);

bool is_unknown_vendor_opcode(uint16_t opcode);

}  // namespace idroid::experimental::hci