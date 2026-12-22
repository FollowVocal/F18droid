// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4 isolated MOCK/design prototype. NOT linked into ikernel.
#pragma once
#include <cstdint>
#include <string>
#include <vector>
#include "bluetooth_build_profile.hpp"

namespace idroid::bluetooth::r117_1_3_4 {

enum class VendorDisposition {
  HandledUpstream,   // only 24B156 upstream path
  Unsupported,       // known opcode, not approved for this build
  Rejected,          // unknown opcode or malformed length; fail-closed
  Unknown
};

struct VendorResult {
  uint8_t opcode_lo = 0;
  VendorDisposition disposition = VendorDisposition::Unknown;
  uint8_t status = 0x01;            // HCI status; 0x01 = Unknown HCI Command
  bool command_complete = false;    // never fabricated for unsupported/rejected
  bool changes_scanning_state = false;
  bool invoked_upstream_24b156 = false;
  bool invoked_22g100_handler = false;
  const char* handler_name = "none";
};

// 22G100 table recovered statically from bluetoothd:
//   0xfe29 -> index 95 -> 0x10016acc0, fixed 3-byte payload, BD_VSC_HP_EDR_HDR
//   0xff2a -> index 4  -> 0x100163624, fixed 3-byte payload, BD_VSC_WRITE_HI_PRIO_CONN
// Neither is approved for controller execution in this round. The 22G100 table is
// independent from 24B156; 0xfe29 is never forwarded to the 24B156 9-byte handler.
class BluetoothVendor22G100 {
 public:
  static constexpr uint16_t kHpEdrHdrOpcode = 0xfe29;
  static constexpr uint16_t kWriteHiPrioConnOpcode = 0xff2a;
  static constexpr std::size_t kHpEdrHdrLength = 3;
  static constexpr std::size_t kWriteHiPrioConnLength = 3;

  bool invoked = false;
  bool scanning_state_mutated = false;

  VendorResult dispatch(uint16_t opcode, const std::vector<uint8_t>& payload) {
    invoked = true;
    VendorResult r;
    r.opcode_lo = static_cast<uint8_t>(opcode & 0xff);
    r.status = 0x01;
    r.command_complete = false;
    r.changes_scanning_state = false;
    r.invoked_22g100_handler = true;
    switch (opcode) {
      case kHpEdrHdrOpcode:
        r.handler_name = "BD_VSC_HP_EDR_HDR";
        if (payload.size() != kHpEdrHdrLength) {
          r.disposition = VendorDisposition::Rejected;
          r.status = 0x12;  // Invalid HCI Command Parameters
          return r;
        }
        // Opcode/length identified statically, semantic fields not fully recovered.
        r.disposition = VendorDisposition::Unsupported;
        r.status = 0x01;
        return r;
      case kWriteHiPrioConnOpcode:
        r.handler_name = "BD_VSC_WRITE_HI_PRIO_CONN";
        if (payload.size() != kWriteHiPrioConnLength) {
          r.disposition = VendorDisposition::Rejected;
          r.status = 0x12;
          return r;
        }
        r.disposition = VendorDisposition::Unsupported;
        r.status = 0x01;
        return r;
      default:
        // 0xfc01 / 0xfce2 / 0xfe37 / 0xfe3b have no confirmed 22G100 handler.
        r.disposition = VendorDisposition::Rejected;
        r.handler_name = "unknown_22g100_vendor_command";
        return r;
    }
  }
};

// 24B156 keeps the original upstream behavior. This is a MOCK model only; the
// production kernel's upstream implementation is not modified.
class BluetoothVendor24B156 {
 public:
  bool invoked = false;
  bool scanning_state_mutated = false;
  bool scanning = false;

  VendorResult dispatch(uint16_t opcode, const std::vector<uint8_t>& payload) {
    invoked = true;
    VendorResult r;
    r.opcode_lo = static_cast<uint8_t>(opcode & 0xff);
    r.invoked_upstream_24b156 = true;
    r.status = 0x00;
    switch (opcode) {
      case 0xfe29:
        r.handler_name = "upstream_24b156_fe29_le_scan_enable";
        if (payload.size() != 9) {
          r.disposition = VendorDisposition::Rejected;
          r.status = 0x12;
          return r;
        }
        r.disposition = VendorDisposition::HandledUpstream;
        r.command_complete = true;
        r.changes_scanning_state = true;
        scanning = payload[0] != 0;
        scanning_state_mutated = true;
        return r;
      case 0xfc01:
      case 0xfce2:
      case 0xfe37:
      case 0xfe3b:
        r.disposition = VendorDisposition::HandledUpstream;
        r.command_complete = true;
        r.handler_name = "upstream_24b156_vendor";
        return r;
      default:
        r.disposition = VendorDisposition::Rejected;
        r.status = 0x01;
        r.handler_name = "unknown_24b156_vendor";
        return r;
    }
  }
};

class BluetoothVendorDispatcher {
 public:
  explicit BluetoothVendorDispatcher(const BluetoothBuildProfile& profile)
      : profile_(profile) {}

  BluetoothVendor22G100 vendor22;
  BluetoothVendor24B156 vendor24;

  VendorResult dispatch(uint16_t opcode, const std::vector<uint8_t>& payload) {
    if (!profile_.valid) {
      VendorResult r;
      r.disposition = VendorDisposition::Rejected;
      r.status = 0x01;
      r.handler_name = "invalid_or_unknown_build";
      return r;
    }
    if (profile_.build == BuildId::Build22G100) {
      // STRICT ISOLATION: never touch vendor24 for 22G100.
      return vendor22.dispatch(opcode, payload);
    }
    if (profile_.build == BuildId::Build24B156) {
      return vendor24.dispatch(opcode, payload);
    }
    VendorResult r;
    r.disposition = VendorDisposition::Rejected;
    r.status = 0x01;
    r.handler_name = "unknown_build";
    return r;
  }

 private:
  BluetoothBuildProfile profile_;
};

}  // namespace idroid::bluetooth::r117_1_3_4
