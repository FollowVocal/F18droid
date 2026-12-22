// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4 isolated MOCK/design prototype. NOT linked into ikernel.
#pragma once
#include <cstdint>
#include <string>
#include <vector>
#include "bluetooth_build_profile.hpp"

namespace idroid::bluetooth::r117_1_3_4 {

enum class InitClass {
  MustImplement,        // failure can block initialization; Guest kernel must answer
  HostParticipation,    // requires Android Host panel cooperation for meaningful result
  VendorSpecial,        // build-specific; must not reuse 24B156 semantics
  SafeUnsupported,      // known safe Unsupported/Unknown-command response if not implemented
  Unknown
};

struct HciInitItem {
  uint16_t opcode = 0;
  const char* name = "";
  InitClass classification = InitClass::Unknown;
  bool failure_blocks_init = true;
  bool fake_success_forbidden = true;
  bool response_path_static_seen = false;
  const char* evidence = "UNKNOWN";
};

inline std::vector<HciInitItem> hciInitMatrix22G100() {
  return {
    {0x0c03, "HCI Reset", InitClass::MustImplement, true, true, true,
     "static: initCmdReset + OI_HCICMD_Reset failed; Reset ignore-error string exists but cannot justify fake success"},
    {0x1001, "Read Local Version Information", InitClass::MustImplement, true, true, true,
     "static: initCmdReadLocalVersionCB @0x1001d8c38"},
    {0x1002, "Read Local Supported Commands", InitClass::MustImplement, true, true, true,
     "static: initCmdReadSupportedCommandsCB @0x1001d8c58"},
    {0x1003, "Read Local Supported Features", InitClass::MustImplement, true, true, true,
     "static: initCmdReadLocalFeaturesCB @0x1001d8dc8"},
    {0x1004, "Read Local Extended Features", InitClass::MustImplement, true, true, true,
     "static: initCmdReadLocalExtendedFeaturesCB @0x1001d8f04"},
    {0x1005, "Read Buffer Size", InitClass::MustImplement, true, true, true,
     "static: OI_HCICMD_ReadBufferSize failed / initCmdReadDeviceBufferSizesCB"},
    {0x1009, "Read BD_ADDR", InitClass::MustImplement, true, true, true,
     "static: initCmdReadBdAddrCB @0x1001d8cf0; one ignore-error branch string"},
    {0x0c01, "Set Event Mask", InitClass::MustImplement, true, true, true,
     "static: initCmdWriteEventMaskCb @0x1001d90c8"},
    {0x0c52, "Set Event Mask Page 2", InitClass::MustImplement, true, true, true,
     "static: initCmdWriteEventMaskPage2Cb @0x1001d9140"},
    {0x2001, "LE Set Event Mask", InitClass::MustImplement, true, true, true,
     "static: initCmdWriteLeEventMaskCb @0x1001d91b8"},
    {0x0c14, "Read Local Name", InitClass::HostParticipation, false, true, true,
     "static: readLocalNameCompleteCB string; value can be supplied by Guest/Host reference"},
    {0x0c23, "Read Class of Device", InitClass::HostParticipation, false, true, true,
     "static: readClassofDeviceCompleteCB string"},
    {0x2003, "LE Read Local Supported Features", InitClass::MustImplement, true, true, true,
     "static: initCmdReadLeLocalSupportedFeaturesCB @0x1001d9040"},
    {0x2002, "LE Read Buffer Size", InitClass::MustImplement, true, true, true,
     "static: initCmdReadLeBufferSizeCB @0x1001d93a0"},
    {0x200f, "LE Read Filter Accept List Size", InitClass::MustImplement, true, true, true,
     "static: initCmdReadLeFilterAcceptListSizeCB @0x1001d9418"},
    {0x201c, "LE Read Supported States", InitClass::MustImplement, true, true, true,
     "static: initCmdReadLeSupportedStatesCB @0x1001d93dc"},
    {0x0c56, "Write Simple Pairing Mode", InitClass::MustImplement, false, true, true,
     "static: initCmdWriteSspCb @0x1001d9230"},
    {0x0c6d, "Write LE Host Supported", InitClass::MustImplement, true, true, true,
     "static: initCmdWriteLeSupportCB @0x1001d925c"},
    {0xfe29, "Vendor 0xfe29 BD_VSC_HP_EDR_HDR", InitClass::VendorSpecial, true, true, true,
     "static: 22G100 index95 0x10016acc0 fixed 3B; unconfirmed -> Unsupported"},
    {0xff2a, "Vendor 0xff2a BD_VSC_WRITE_HI_PRIO_CONN", InitClass::VendorSpecial, true, true, true,
     "static: 22G100 index4 0x100163624 fixed 3B; unconfirmed -> Unsupported"},
  };
}

struct ResetEffect {
  bool clears_central = false;
  bool clears_classic = false;
  bool clears_accessory = false;
  bool clears_visibility = false;
  bool preserves_bd_addr = false;
  bool resets_scanning = false;
  bool resets_pairing = false;
  bool affects_transport_fd = false;
  bool clears_name_class_eir = false;
};

// Production F18 upstream 24B156 behavior from kernel/bluetooth.cpp: Controller
// reset copies only address; serve() closes accessory and classic and tears down
// scan/inquiry/offer endpoints when state changes. Socket fd itself is not reset.
inline ResetEffect resetEffectProductionF18() {
  ResetEffect e;
  e.clears_central = true;
  e.clears_classic = true;
  e.clears_accessory = true;
  e.clears_visibility = true;       // page_scan / visibility state is in Controller and reset
  e.preserves_bd_addr = true;
  e.resets_scanning = true;
  e.resets_pairing = true;
  e.affects_transport_fd = false;   // transport socket persists; endpoints may be closed
  e.clears_name_class_eir = true;
  return e;
}

// 22G100 runtime reset semantics are not yet device-verified. This model is
// deliberately conservative and is NOT claimed as production behavior.
inline ResetEffect resetEffect22G100UnknownModel() {
  return ResetEffect{};  // all UNKNOWN/false until device observation
}

// Pure MOCK transport lifecycle model. No file descriptors are opened by tests.
class MockH4Transport {
 public:
  bool open_in = false;
  bool open_out = false;
  bool in_fd_open = false;
  bool out_fd_open = false;
  bool worker_running = false;
  bool fail_second_open = false;
  int writes = 0;
  int reads = 0;
  int leaked_fds = 0;
  std::string last_error;

  bool openEndpoints(bool fail_in, bool fail_out) {
    closeAll();
    if (fail_in) { last_error = "open -in failed"; return false; }
    in_fd_open = true; open_in = true;
    if (fail_out) {
      last_error = "open -out failed; rollback -in";
      closeAll();  // rollback previously opened endpoint
      return false;
    }
    out_fd_open = true; open_out = true;
    worker_running = true;
    return true;
  }

  // Commands/ACL go Guest -> Kernel; Events/ACL go Kernel -> Guest.
  bool writeCommandFrame() { if (!worker_running || !open_in) return false; ++writes; return true; }
  bool writeEventFrame() { if (!worker_running || !open_out) return false; ++reads; return true; }
  void peerEof() { closeAll(); }
  void stop() { closeAll(); }

  void closeAll() {
    open_in = open_out = false;
    in_fd_open = out_fd_open = false;
    worker_running = false;
    leaked_fds = 0;
  }
};

}  // namespace idroid::bluetooth::r117_1_3_4
