// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4A isolated MOCK/design prototype. NOT linked into ikernel.
// Vendor commands are modelled, not executed. No Command Complete is fabricated.
#pragma once
#include <cstdint>
#include <optional>
#include <string>
#include <vector>
#include "bluetooth_build_profile.hpp"

namespace idroid::bluetooth::r117_1_3_4 {

// There is deliberately no "HandledUpstream" disposition: a simplified model is
// never presented as a complete real upstream implementation.
enum class VendorDisposition {
  Unsupported,           // 22G100 requests with no recovered handler semantics
  Rejected,              // unknown command: fail-closed status 0x01
  UpstreamReferenceMock  // MOCK model of a known 24B156 source branch only
};

enum class VendorEvidence { Unknown, StaticObserved, SourceConfirmed, RuntimeVerified };

struct VendorCommand {
  uint16_t opcode = 0;
  const char* name = "UNKNOWN";
  VendorDisposition disposition = VendorDisposition::Rejected;
  std::optional<uint8_t> index = std::nullopt;
  std::optional<uint64_t> handler = std::nullopt;
  std::optional<uint8_t> payload_length = std::nullopt;
  bool command_complete = false;  // never true in this prototype
  uint8_t status = 0xFF;          // 0xFF = no HCI status is simulated
  VendorEvidence evidence = VendorEvidence::Unknown;
  // Reference-model details (24B156 only); none of these is a real execution.
  bool upstream_source_branch_confirmed = false;
  std::optional<uint8_t> confirmed_min_param_length = std::nullopt;
  std::optional<uint8_t> confirmed_max_param_length = std::nullopt;
  const char* upstream_source_state_change = "UNKNOWN";
  bool upstream_state_change_confirmed = false;
  const char* unconfirmed = "all parameter semantics, response data, completion type";
  const char* source = "UNKNOWN";
  // 22G100 static follow-up dataflow (still not parameter field names).
  const char* static_note = "";
};

using VendorTable = std::vector<VendorCommand>;

inline const VendorCommand* findVendorCommand(const VendorTable& table, uint16_t opcode) {
  for (const auto& c : table) if (c.opcode == opcode) return &c;
  return nullptr;
}

inline VendorCommand dispatchVendor(const VendorTable& table, uint16_t opcode,
                                    const uint8_t* params = nullptr, size_t n = 0) {
  (void)params;
  const VendorCommand* c = findVendorCommand(table, opcode);
  if (c) {
    bool bad = false;
    if (c->payload_length && n != static_cast<size_t>(*c->payload_length)) bad = true;
    if (c->confirmed_min_param_length && n < static_cast<size_t>(*c->confirmed_min_param_length)) bad = true;
    if (c->confirmed_max_param_length && n > static_cast<size_t>(*c->confirmed_max_param_length)) bad = true;
    if (bad) {
      VendorCommand r = *c;
      r.disposition = VendorDisposition::Rejected;
      r.status = 0x12;
      r.command_complete = false;
      return r;
    }
    return *c;
  }
  VendorCommand unknown;
  unknown.opcode = opcode;
  unknown.disposition = VendorDisposition::Rejected;
  unknown.status = 0x01;
  unknown.command_complete = false;
  return unknown;
}

// 22G100 table: corrected attribution preserved. 0xfe29 is BD_VSC_HP_EDR_HDR
// (handler 0x10016acc0, 3-byte payload), NOT WRITE_HI_PRIO_CONN.
inline VendorTable vendorTable22G100() {
  VendorTable t;
  {
    VendorCommand c;
    c.opcode = 0xfe29;
    c.name = "BD_VSC_HP_EDR_HDR";
    c.disposition = VendorDisposition::Unsupported;
    c.index = 95;
    c.handler = 0x10016acc0;
    c.payload_length = 3;
    c.evidence = VendorEvidence::StaticObserved;
    c.source = "22G100 bluetoothd table entry + handler 0x10016acc0";
    c.static_note = "payload[0]=input object byte0, payload[1]=input object byte1, payload[2]=low byte of handler arg1; field names UNKNOWN";
    t.push_back(c);
  }
  {
    VendorCommand c;
    c.opcode = 0xff2a;
    c.name = "BD_VSC_WRITE_HI_PRIO_CONN";
    c.disposition = VendorDisposition::Unsupported;
    c.index = 4;
    c.handler = 0x100163624;
    c.payload_length = 3;
    c.evidence = VendorEvidence::StaticObserved;
    c.source = "22G100 bluetoothd table entry + handler 0x100163624";
    c.static_note = "payload[0]=x0 byte0, payload[1]=x0 byte1, payload[2]=low byte of x1; field names UNKNOWN";
    t.push_back(c);
  }
  // No 22G100 send-path evidence found for these four: stay UNKNOWN/Unsupported.
  for (uint16_t op : {0xfc01u, 0xfce2u, 0xfe37u, 0xfe3bu}) {
    VendorCommand c;
    c.opcode = op;
    c.name = "UNKNOWN_22G100";
    c.disposition = VendorDisposition::Rejected;
    c.status = 0x01;
    c.evidence = VendorEvidence::Unknown;
    c.source = "no 22G100 send path recovered; never inherited from 24B156";
    t.push_back(c);
  }
  return t;
}

// 24B156 reference model: records what kernel/bluetooth.cpp actually does,
// but returns UpstreamReferenceMock and never claims complete execution.
inline VendorTable vendorTable24B156() {
  VendorTable t;
  {
    VendorCommand c;
    c.opcode = 0xfc01;
    c.name = "UNKNOWN_24B156_FC01";
    c.disposition = VendorDisposition::UpstreamReferenceMock;
    c.evidence = VendorEvidence::SourceConfirmed;
    c.source = "kernel/bluetooth.cpp:252";
    c.upstream_source_branch_confirmed = true;
    c.upstream_source_state_change = "write(address, sizeof address)";
    c.upstream_state_change_confirmed = true;
    c.unconfirmed = "parameter length/fields, real response, completion";
    t.push_back(c);
  }
  {
    VendorCommand c;
    c.opcode = 0xfce2;
    c.name = "UNKNOWN_24B156_FCE2";
    c.disposition = VendorDisposition::UpstreamReferenceMock;
    c.evidence = VendorEvidence::SourceConfirmed;
    c.confirmed_min_param_length = 4;
    c.confirmed_max_param_length = 251;
    c.upstream_source_branch_confirmed = true;
    c.upstream_source_state_change = "memcpy(data, p, n); event[2] += n";
    c.upstream_state_change_confirmed = true;
    c.source = "kernel/bluetooth.cpp:253-256";
    c.unconfirmed = "meaning of data bytes, real response, completion";
    t.push_back(c);
  }
  {
    VendorCommand c;
    c.opcode = 0xfe29;
    c.name = "UNKNOWN_24B156_FE29";
    c.disposition = VendorDisposition::UpstreamReferenceMock;
    c.evidence = VendorEvidence::SourceConfirmed;
    c.confirmed_min_param_length = 9;
    c.confirmed_max_param_length = 9;
    c.upstream_source_branch_confirmed = true;
    c.upstream_source_state_change = "p[0]<=1 or 0x19 else status 0x12; scanning = p[0]!=0";
    c.upstream_state_change_confirmed = true;
    c.source = "kernel/bluetooth.cpp:257-263";
    c.unconfirmed = "remaining 8 parameter bytes, real response, completion";
    t.push_back(c);
  }
  {
    VendorCommand c;
    c.opcode = 0xfe37;
    c.name = "UNKNOWN_24B156_FE37";
    c.disposition = VendorDisposition::UpstreamReferenceMock;
    c.evidence = VendorEvidence::SourceConfirmed;
    c.confirmed_min_param_length = 12;
    c.confirmed_max_param_length = 12;
    c.upstream_source_branch_confirmed = true;
    c.upstream_source_state_change = "none in branch (required(12) only)";
    c.upstream_state_change_confirmed = true;
    c.source = "kernel/bluetooth.cpp:264";
    c.unconfirmed = "all 12 parameter fields, response, completion";
    t.push_back(c);
  }
  {
    VendorCommand c;
    c.opcode = 0xfe3b;
    c.name = "UNKNOWN_24B156_FE3B";
    c.disposition = VendorDisposition::UpstreamReferenceMock;
    c.evidence = VendorEvidence::SourceConfirmed;
    c.confirmed_min_param_length = 1;
    c.confirmed_max_param_length = 1;
    c.upstream_source_branch_confirmed = true;
    c.upstream_source_state_change = "event[2] += 248";
    c.upstream_state_change_confirmed = true;
    c.source = "kernel/bluetooth.cpp:265-267";
    c.unconfirmed = "parameter meaning, real response, completion";
    t.push_back(c);
  }
  return t;
}

}  // namespace idroid::bluetooth::r117_1_3_4
