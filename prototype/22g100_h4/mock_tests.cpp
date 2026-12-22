// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4 MOCK/offline tests. Pure C++; isolated from ikernel, real H4
// endpoints, BluetoothAdapter, IOKit registry and guest processes.
#include <cstdio>
#include <functional>
#include <map>
#include <string>
#include <vector>

#include "bluetooth_build_profile.hpp"
#include "bluetooth_vendor_dispatcher.hpp"
#include "bluetooth_iokit_profile.hpp"
#include "bluetooth_hci_init_model.hpp"
#include "bluetooth_experimental_gate.hpp"

using namespace idroid::bluetooth::r117_1_3_4;

static int g_total = 0;
static int g_failed = 0;

static void run(const std::string& name, const std::function<bool()>& body) {
  ++g_total;
  bool ok = body();
  if (ok) {
    std::printf("PASS MOCK_VERIFIED %s\n", name.c_str());
  } else {
    std::printf("FAIL MOCK %s\n", name.c_str());
    ++g_failed;
  }
}

static BluetoothBuildProfile p22() { return selectProfile("iPhone14,7", "22G100", "24.6.0"); }
static BluetoothBuildProfile p24() { return selectProfile("iPhone14,7", "24B156", "24.5.0"); }

int main() {
  std::printf("R117.1.3.4 isolated prototype MOCK test suite\n");
  std::printf("MODE=MOCK ONLY; no DEVICE_VERIFIED results are produced.\n");

  run("Bluetooth22G100ProfileTest", [] {
    auto p = p22();
    return p.valid && p.build == BuildId::Build22G100 &&
           p.caps.virtual_transport_parser_present &&
           !p.caps.h4_runtime_supported && !p.caps.h4_approved &&
           !p.caps.vendor_commands_complete && !p.caps.iokit_profile_verified &&
           !p.caps.bluetooth_manager_verified && p.caps.host_panel_available &&
           !p.caps.experimental_h4_authorized;
  });

  run("Bluetooth24B156ProfileTest", [] {
    auto p = p24();
    return p.valid && p.build == BuildId::Build24B156 &&
           p.caps.virtual_transport_parser_present &&
           p.caps.h4_runtime_supported && p.caps.h4_approved &&
           p.caps.vendor_commands_complete && p.caps.iokit_profile_verified &&
           p.caps.bluetooth_manager_verified && p.caps.host_panel_available &&
           !p.caps.experimental_h4_authorized;
  });

  run("BluetoothUnknownBuildFailClosedTest", [] {
    auto a = selectProfile("iPhone14,7", "23A000", "24.6.0");
    auto b = selectProfile("iPhone14,8", "24B156", "24.5.0");
    auto c = selectProfile("iPhone14,7", "22G100", "24.5.0");
    auto d = selectProfile("iPhone14,7", "", "");
    for (auto* p : {&a, &b, &c, &d}) {
      if (p->valid || p->caps.h4_runtime_supported || p->caps.h4_approved ||
          p->caps.vendor_commands_complete || p->caps.experimental_h4_authorized)
        return false;
    }
    return true;
  });

  run("BluetoothFE29IsolationTest", [] {
    auto a = p22();
    BluetoothVendorDispatcher d22(a);
    auto r22 = d22.dispatch(0xfe29, {1, 2, 3});
    bool iso22 = d22.vendor22.invoked && !d22.vendor24.invoked &&
                 r22.invoked_22g100_handler && !r22.invoked_upstream_24b156 &&
                 r22.disposition == VendorDisposition::Unsupported &&
                 !r22.command_complete && !d22.vendor22.scanning_state_mutated &&
                 !d22.vendor24.scanning;
    auto b = p24();
    BluetoothVendorDispatcher d24(b);
    auto r24 = d24.dispatch(0xfe29, std::vector<uint8_t>(9, 0));
    bool up24 = d24.vendor24.invoked && !d24.vendor22.invoked &&
                r24.disposition == VendorDisposition::HandledUpstream &&
                d24.vendor24.scanning == false;
    return iso22 && up24;
  });

  run("BluetoothVendorCommandLengthTest", [] {
    auto a = p22();
    BluetoothVendorDispatcher d(a);
    auto ok3 = d.dispatch(0xfe29, {0, 0, 0});
    auto bad2 = d.dispatch(0xfe29, {0, 0});
    auto bad4 = d.dispatch(0xfe29, {0, 0, 0, 0});
    auto w3 = d.dispatch(0xff2a, {0, 0, 0});
    auto w2 = d.dispatch(0xff2a, {0, 0});
    auto b = p24();
    BluetoothVendorDispatcher d24(b);
    auto u8 = d24.dispatch(0xfe29, std::vector<uint8_t>(8, 0));
    auto u9 = d24.dispatch(0xfe29, std::vector<uint8_t>(9, 0));
    return ok3.disposition == VendorDisposition::Unsupported &&
           bad2.disposition == VendorDisposition::Rejected && bad2.status == 0x12 &&
           bad4.disposition == VendorDisposition::Rejected && bad4.status == 0x12 &&
           w3.disposition == VendorDisposition::Unsupported &&
           w2.disposition == VendorDisposition::Rejected && w2.status == 0x12 &&
           u8.disposition == VendorDisposition::Rejected && u8.status == 0x12 &&
           u9.disposition == VendorDisposition::HandledUpstream;
  });

  run("BluetoothVendorUnknownRejectTest", [] {
    auto a = p22();
    BluetoothVendorDispatcher d(a);
    for (uint16_t op : {0xfc01, 0xfce2, 0xfe37, 0xfe3b, 0x1234, 0xffff}) {
      auto r = d.dispatch(op, std::vector<uint8_t>(16, 0));
      if (r.disposition != VendorDisposition::Rejected || r.status != 0x01 ||
          r.command_complete || r.changes_scanning_state)
        return false;
    }
    return true;
  });

  run("BluetoothNoFakeCommandSuccessTest", [] {
    auto a = p22();
    BluetoothVendorDispatcher d(a);
    bool ok = true;
    for (uint16_t op : {0xfe29, 0xff2a, 0xfc01, 0xfce2, 0xfe37, 0xfe3b, 0x0001}) {
      auto r = d.dispatch(op, std::vector<uint8_t>(3, 0));
      if (r.disposition == VendorDisposition::HandledUpstream) ok = false;
      if (r.command_complete) ok = false;
      if (r.status == 0x00) ok = false;
      if (r.changes_scanning_state || d.vendor22.scanning_state_mutated) ok = false;
    }
    return ok;
  });

  run("BluetoothIOKitProfileTest", [] {
    auto a = iokitProfile22G100();
    auto b = iokitProfile24B156();
    return a.build == BuildId::Build22G100 && b.build == BuildId::Build24B156 &&
           a.apple_oly_hal && a.apple_sunrise_bluetooth &&
           !a.apple_sunrise_is_olyhal_fallback && !a.runtime_registry_verified &&
           !a.profile_verified && !a.may_create_unverified_service &&
           !a.userclient_ioserviceopen_binding_confirmed && b.profile_verified;
  });

  run("BluetoothHWIdentifiersTest", [] {
    auto p = iokitProfile22G100();
    bool keys = true;
    const char* expected[] = {"C", "s", "P", "V", "M", "m"};
    for (int i = 0; i < 6; ++i) {
      auto* spec = p.find(expected[i]);
      if (!spec || !spec->static_observed || spec->kind == CFKind::Unknown) keys = false;
    }
    auto* c = p.find("C");
    keys = keys && c && c->kind == CFKind::Number && c->required;
    std::map<std::string, CFKind> vals = {{"C", CFKind::Number}, {"s", CFKind::String},
                                          {"P", CFKind::String}, {"V", CFKind::String},
                                          {"M", CFKind::String}, {"m", CFKind::String}};
    bool ok = validateHWIdentifiers(true, vals, p) == HWIdentifierValidation::Ok;
    bool retry = validateHWIdentifiers(false, {}, p) == HWIdentifierValidation::RetryMissingDictionary;
    auto no_c = vals; no_c.erase("C");
    bool fail_c = validateHWIdentifiers(true, no_c, p) == HWIdentifierValidation::FailMissingC;
    auto wrong = vals; wrong["C"] = CFKind::String;
    bool wrong_type = validateHWIdentifiers(true, wrong, p) == HWIdentifierValidation::FailWrongType;
    return keys && ok && retry && fail_c && wrong_type && !c->runtime_value_verified;
  });

  run("BluetoothManagerPowerModelTest", [] {
    // Pure MOCK model of BluetoothManager.framework client-side semantics.
    struct Mgr {
      bool available = true;
      bool powered = true;
      bool client_entitlement = true;
      bool kernel_gate_open = false;
      bool callback_fired = false;
      bool noop_due_to_gate = false;
      bool setPowered(bool on) {
        if (!available || !client_entitlement) return false;
        if (!kernel_gate_open) {
          noop_due_to_gate = true;       // safe no-op when production gate is closed
          callback_fired = true;         // async completion still reported as no-op
          return true;                   // call accepted, NOT proof of power-off
        }
        powered = on;
        callback_fired = true;
        return true;
      }
    };
    Mgr m;
    bool accepted = m.setPowered(false);
    bool noop_ok = accepted && m.noop_due_to_gate && m.powered == true &&
                   m.callback_fired && !m.kernel_gate_open;
    m.kernel_gate_open = true;
    m.callback_fired = false;
    bool real_off = m.setPowered(false) && !m.powered && m.callback_fired;
    return noop_ok && real_off;
  });

  run("BluetoothHCIResetTest", [] {
    auto prod = resetEffectProductionF18();
    auto unknown22 = resetEffect22G100UnknownModel();
    bool prod_ok = prod.clears_central && prod.clears_classic && prod.clears_accessory &&
                   prod.clears_visibility && prod.preserves_bd_addr &&
                   prod.resets_scanning && prod.resets_pairing &&
                   !prod.affects_transport_fd && prod.clears_name_class_eir;
    bool unknown_ok = !unknown22.clears_central && !unknown22.preserves_bd_addr;
    return prod_ok && unknown_ok;
  });

  run("BluetoothHCIInitializationModelTest", [] {
    auto m = hciInitMatrix22G100();
    bool has_reset = false, has_version = false, has_cmds = false, has_feat = false;
    bool has_buf = false, has_addr = false, has_evt = false, has_le_evt = false;
    bool has_name = false, has_class = false, has_le_feat = false, has_vendor = false;
    for (const auto& x : m) {
      if (!x.fake_success_forbidden) return false;
      if (x.opcode == 0x0c03) has_reset = true;
      if (x.opcode == 0x1001) has_version = true;
      if (x.opcode == 0x1002) has_cmds = true;
      if (x.opcode == 0x1003) has_feat = true;
      if (x.opcode == 0x1005) has_buf = true;
      if (x.opcode == 0x1009) has_addr = true;
      if (x.opcode == 0x0c01) has_evt = true;
      if (x.opcode == 0x2001) has_le_evt = true;
      if (x.opcode == 0x0c14) has_name = true;
      if (x.opcode == 0x0c23) has_class = true;
      if (x.opcode == 0x2003) has_le_feat = true;
      if (x.opcode == 0xfe29) has_vendor = x.classification == InitClass::VendorSpecial;
    }
    return has_reset && has_version && has_cmds && has_feat && has_buf &&
           has_addr && has_evt && has_le_evt && has_name && has_class &&
           has_le_feat && has_vendor;
  });

  run("BluetoothTransportOpenRollbackTest", [] {
    MockH4Transport t;
    bool fail_out = !t.openEndpoints(false, true);
    bool out_clean = fail_out && !t.open_in && !t.open_out && !t.in_fd_open &&
                     !t.out_fd_open && !t.worker_running && t.leaked_fds == 0;
    bool fail_in = !t.openEndpoints(true, false);
    bool in_clean = fail_in && !t.open_in && !t.open_out && t.leaked_fds == 0;
    return out_clean && in_clean;
  });

  run("BluetoothTransportLifecycleTest", [] {
    MockH4Transport t;
    bool opened = t.openEndpoints(false, false);
    bool io = opened && t.worker_running && t.writeCommandFrame() &&
              t.writeEventFrame() && t.writes == 1 && t.reads == 1;
    t.peerEof();
    bool eof_clean = !t.worker_running && !t.open_in && !t.open_out && t.leaked_fds == 0;
    bool opened2 = t.openEndpoints(false, false);
    t.stop();
    bool stop_clean = opened2 && !t.worker_running && !t.open_out && t.leaked_fds == 0;
    return opened && io && eof_clean && stop_clean;
  });

  run("BluetoothHostKernelGateTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    auto b = p24();
    // Host panel availability is independent from kernel H4 production approval.
    return a.caps.host_panel_available && !g.productionH4Allowed(a) &&
           b.caps.host_panel_available && g.productionH4Allowed(b);
  });

  run("BluetoothExperimentalGateTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    ExperimentAuthorization none;
    bool closed = !g.experimentalH4Allowed(a, none);
    auto auth = g.issueMockAuthorization(a, 1);
    bool opened_mock = g.experimentalH4Allowed(a, auth);
    bool production_unchanged = !g.productionH4Allowed(a);
    return closed && opened_mock && production_unchanged;
  });

  run("BluetoothProductionGateIsolationTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    bool before = g.productionH4Allowed(a);
    auto auth = g.issueMockAuthorization(a, 2);
    bool exp = g.experimentalH4Allowed(a, auth);
    bool after = g.productionH4Allowed(a);
    auto a2 = a;
    a2.caps.experimental_h4_authorized = true;
    bool prod_still_closed = !g.productionH4Allowed(a2);
    return !before && exp && !after && prod_still_closed &&
           !auth.affects_production_gate;
  });

  run("BluetoothExperimentAuthorizationTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    ExperimentAuthorization bad_machine = g.issueMockAuthorization(a, 3);
    bad_machine.machine = "iPhone14,8";
    ExperimentAuthorization bad_build = g.issueMockAuthorization(a, 4);
    bad_build.os_build = "24B156";
    ExperimentAuthorization bad_darwin = g.issueMockAuthorization(a, 5);
    bad_darwin.darwin = "24.5.0";
    ExperimentAuthorization bad_flag = g.issueMockAuthorization(a, 6);
    bad_flag.affects_production_gate = true;
    return !g.experimentalH4Allowed(a, bad_machine) &&
           !g.experimentalH4Allowed(a, bad_build) &&
           !g.experimentalH4Allowed(a, bad_darwin) &&
           !g.experimentalH4Allowed(a, bad_flag);
  });

  run("BluetoothExperimentRevocationTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    auto auth = g.issueMockAuthorization(a, 7);
    bool before = g.experimentalH4Allowed(a, auth);
    g.revoke(auth);
    bool after = !g.experimentalH4Allowed(a, auth);
    return before && after && auth.revoked && !auth.granted;
  });

  run("BluetoothNoGuestIdentitySpoofTest", [] {
    auto spoof = selectProfileAllowingNoOverride(
        "iPhone14,7", "22G100", "24.6.0", "h4=1;experimental=1;build=24B156;darwin=24.5.0");
    auto mixed = selectProfile("iPhone14,7", "24B156", "24.6.0");
    auto mixed2 = selectProfile("iPhone14,8", "22G100", "24.6.0");
    return spoof.valid && spoof.build == BuildId::Build22G100 &&
           !spoof.caps.h4_approved && !spoof.caps.h4_runtime_supported &&
           !spoof.caps.experimental_h4_authorized &&
           !mixed.valid && !mixed2.valid;
  });

  run("BluetoothRollbackReadinessTest", [] {
    RollbackReadiness actual;  // current round: independent guest copy/rollback not proven
    bool default_not_ready = !actual.allRollbackProven();
    RollbackReadiness full;
    full.snapshot_defined = true;
    full.config_location_defined = true;
    full.temporary_profile_defined = true;
    full.experiment_kernel_defined = true;
    full.host_apk_defined = true;
    full.production_gate_restore_proven = true;
    full.guest_restore_proven = true;
    full.data_integrity_check_proven = true;
    full.stable_1213_restore_proven = true;
    bool logic_ready = full.allRollbackProven();
    return default_not_ready && logic_ready;
  });

  run("BluetoothNoH4InjectionTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    ExperimentAuthorization none;
    MockH4Transport t;  // never opened: production gate closed, no experimental auth
    bool canWrite = t.writeCommandFrame();
    bool canRead = t.writeEventFrame();
    return !g.productionH4Allowed(a) && !g.experimentalH4Allowed(a, none) &&
           !canWrite && !canRead && t.writes == 0 && t.reads == 0 &&
           !t.worker_running && t.leaked_fds == 0;
  });

  std::printf("SUMMARY total=%d passed=%d failed=%d mode=MOCK_ONLY\n",
              g_total, g_total - g_failed, g_failed);
  return g_failed == 0 ? 0 : 1;
}
