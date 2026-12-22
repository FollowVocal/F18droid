// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4A MOCK/offline tests. Pure C++; isolated from ikernel, real H4
// endpoints, BluetoothAdapter, IOKit registry and guest processes.
#include <cstdio>
#include <functional>
#include <map>
#include <optional>
#include <string>
#include <vector>

#include "bluetooth_build_profile.hpp"
#include "bluetooth_vendor_dispatcher.hpp"
#include "bluetooth_iokit_profile.hpp"
#include "bluetooth_hci_init_model.hpp"
#include "bluetooth_experimental_gate.hpp"
#include "bluetooth_manager_model.hpp"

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
static TransportOpenPolicy mockPolicy() {
  TransportOpenPolicy p;
  p.allow_mock_transport = true;
  return p;
}

int main() {
  std::printf("R117.1.3.4A isolated prototype MOCK test suite\n");
  std::printf("MODE=MOCK ONLY; no DEVICE_VERIFIED results are produced.\n");

  // ---- Original 22 tests (names and core assertions preserved) ----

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
    auto t22 = vendorTable22G100();
    auto r22 = dispatchVendor(t22, 0xfe29, nullptr, 3);
    bool iso22 = r22.disposition == VendorDisposition::Unsupported &&
                 r22.name == std::string("BD_VSC_HP_EDR_HDR") &&
                 r22.handler && *r22.handler == 0x10016acc0 &&
                 !r22.command_complete && r22.status != 0x00;
    auto t24 = vendorTable24B156();
    std::vector<uint8_t> p9(9, 0);
    auto r24 = dispatchVendor(t24, 0xfe29, p9.data(), p9.size());
    bool up24 = r24.disposition == VendorDisposition::UpstreamReferenceMock &&
                !r24.command_complete && r24.status == 0xFF &&
                r24.evidence == VendorEvidence::SourceConfirmed;
    return iso22 && up24;
  });

  run("BluetoothVendorCommandLengthTest", [] {
    auto t22 = vendorTable22G100();
    auto ok3 = dispatchVendor(t22, 0xfe29, nullptr, 3);
    auto bad2 = dispatchVendor(t22, 0xfe29, nullptr, 2);
    auto bad4 = dispatchVendor(t22, 0xfe29, nullptr, 4);
    auto w3 = dispatchVendor(t22, 0xff2a, nullptr, 3);
    auto w2 = dispatchVendor(t22, 0xff2a, nullptr, 2);
    auto t24 = vendorTable24B156();
    auto u8 = dispatchVendor(t24, 0xfe29, nullptr, 8);
    auto u9 = dispatchVendor(t24, 0xfe29, nullptr, 9);
    return ok3.disposition == VendorDisposition::Unsupported &&
           bad2.disposition == VendorDisposition::Rejected && bad2.status == 0x12 &&
           bad4.disposition == VendorDisposition::Rejected && bad4.status == 0x12 &&
           w3.disposition == VendorDisposition::Unsupported &&
           w2.disposition == VendorDisposition::Rejected && w2.status == 0x12 &&
           u8.disposition == VendorDisposition::Rejected && u8.status == 0x12 &&
           u9.disposition == VendorDisposition::UpstreamReferenceMock;
  });

  run("BluetoothVendorUnknownRejectTest", [] {
    auto t22 = vendorTable22G100();
    for (uint16_t op : {0xfc01, 0xfce2, 0xfe37, 0xfe3b, 0x1234, 0xffff}) {
      auto r = dispatchVendor(t22, op, nullptr, 16);
      if (r.disposition != VendorDisposition::Rejected || r.status != 0x01 ||
          r.command_complete)
        return false;
    }
    return true;
  });

  run("BluetoothNoFakeCommandSuccessTest", [] {
    auto t22 = vendorTable22G100();
    bool ok = true;
    for (uint16_t op : {0xfe29, 0xff2a, 0xfc01, 0xfce2, 0xfe37, 0xfe3b, 0x0001}) {
      auto r = dispatchVendor(t22, op, nullptr, 3);
      if (r.disposition == VendorDisposition::UpstreamReferenceMock) ok = false;
      if (r.command_complete) ok = false;
      if (r.status == 0x00) ok = false;
    }
    return ok;
  });

  run("BluetoothIOKitProfileTest", [] {
    auto a = iokitProfile22G100();
    auto b = iokitProfile24B156();
    return a.build == BuildId::Build22G100 && b.build == BuildId::Build24B156 &&
           a.apple_oly_hal == FieldEvidence::StaticObserved &&
           a.apple_sunrise_bluetooth == FieldEvidence::StaticObserved &&
           !a.apple_sunrise_is_olyhal_fallback &&
           a.runtime_registry_verified == FieldEvidence::Unknown &&
           a.profile_verified == FieldEvidence::Unknown &&
           !a.may_create_unverified_service &&
           a.userclient_ioserviceopen_binding_confirmed == FieldEvidence::Unknown &&
           b.profile_verified == FieldEvidence::Unknown;
  });

  run("BluetoothHWIdentifiersTest", [] {
    auto p = iokitProfile22G100();
    bool keys = true;
    const char* expected[] = {"C", "s", "P", "V", "M", "m"};
    for (int i = 0; i < 6; ++i) {
      auto* spec = p.find(expected[i]);
      if (!spec || spec->evidence == FieldEvidence::Unknown ||
          spec->kind == CFKind::Unknown) keys = false;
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
    return keys && ok && retry && fail_c && wrong_type && !isRuntimeVerified(c->evidence);
  });

  run("BluetoothManagerPowerModelTest", [] {
    // Pure MOCK client-side semantics: gate closed is a safe no-op; gate open
    // accepts a request without faking immediate power-off or a callback.
    BluetoothManagerModel m;
    m.kernel_gate_open = false;
    m.powered = true;
    auto noop = m.requestSetPowered(false);
    bool noop_ok = noop == ManagerRequestDisposition::SafeNoOpGateClosed &&
                   m.powered && !m.callback_generated;
    m.kernel_gate_open = true;
    m.available = true;
    m.client_entitlement = true;
    m.powered = true;
    auto accepted = m.requestSetPowered(false);
    bool not_immediate = accepted == ManagerRequestDisposition::RequestAccepted &&
                         m.powered && m.async_completion_unknown &&
                         !m.callback_generated;
    m.observePowerState(false);
    bool observed = !m.powered && !m.async_completion_unknown && !m.callback_generated;
    return noop_ok && not_immediate && observed;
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
    auto is = [](const HciInitItem& x, uint16_t op) { return x.opcode && *x.opcode == op; };
    for (const auto& x : m) {
      if (!x.fake_success_forbidden) return false;
      if (is(x, 0x0c03)) has_reset = true;
      if (is(x, 0x1001)) has_version = true;
      if (is(x, 0x1002)) has_cmds = true;
      if (is(x, 0x1003)) has_feat = true;
      if (is(x, 0x1005)) has_buf = true;
      if (is(x, 0x1009)) has_addr = true;
      if (is(x, 0x0c01)) has_evt = true;
      if (is(x, 0x2001)) has_le_evt = true;
      if (is(x, 0x0c14)) has_name = true;
      if (is(x, 0x0c23)) has_class = true;
      if (is(x, 0x2003)) has_le_feat = true;
      if (is(x, 0xfe29)) has_vendor = x.classification == InitClass::VendorSpecial;
    }
    return has_reset && has_version && has_cmds && has_feat && has_buf &&
           has_addr && has_evt && has_le_evt && has_name && has_class &&
           has_le_feat && has_vendor;
  });

  run("BluetoothTransportOpenRollbackTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    auto auth = g.issueMockAuthorization(profile, 1);
    MockH4Transport t;
    auto fail_out = t.openEndpoints(profile, g, auth, mockPolicy(), 1, false, true);
    bool out_clean = fail_out.route == TransportRoute::Rejected &&
                     fail_out.first_endpoint_rolled_back &&
                     !t.open_in && !t.open_out && !t.in_fd_open &&
                     !t.out_fd_open && !t.worker_running && t.leaked_fds == 0;
    auto fail_in = t.openEndpoints(profile, g, auth, mockPolicy(), 1, true, false);
    bool in_clean = fail_in.route == TransportRoute::Rejected &&
                    !t.open_in && !t.open_out && t.leaked_fds == 0;
    return out_clean && in_clean;
  });

  run("BluetoothTransportLifecycleTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    auto auth = g.issueMockAuthorization(profile, 2);
    MockH4Transport t;
    auto r = t.openEndpoints(profile, g, auth, mockPolicy(), 1);
    bool opened = r.route == TransportRoute::IsolatedMock && t.worker_running;
    bool io = opened && t.writeCommandFrame(profile, g, auth, 1) &&
              t.writeEventFrame(profile, g, auth, 1) && t.writes == 1 && t.reads == 1;
    t.peerEof();
    bool eof_clean = !t.worker_running && !t.open_in && !t.open_out && t.leaked_fds == 0;
    auto r2 = t.openEndpoints(profile, g, auth, mockPolicy(), 1);
    t.stop();
    bool stop_clean = r2.route == TransportRoute::IsolatedMock &&
                      !t.worker_running && !t.open_out && t.leaked_fds == 0;
    return opened && io && eof_clean && stop_clean;
  });

  run("BluetoothHostKernelGateTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    auto b = p24();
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
    RollbackReadiness actual;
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
    MockH4Transport t;
    auto open = t.openEndpoints(a, g, none, mockPolicy(), 1);
    bool canWrite = t.writeCommandFrame(a, g, none, 1);
    bool canRead = t.writeEventFrame(a, g, none, 1);
    return !g.productionH4Allowed(a) && !g.experimentalH4Allowed(a, none) &&
           open.route == TransportRoute::Rejected &&
           !canWrite && !canRead && t.writes == 0 && t.reads == 0 &&
           !t.worker_running && t.leaked_fds == 0;
  });

  // ---- New R117.1.3.4A IOKit tests ----

  run("BluetoothIOKitProfileIndependenceTest", [] {
    auto a = iokitProfile22G100();
    auto b = iokitProfile24B156();
    auto a_mut = a;
    a_mut.profile_verified = FieldEvidence::RuntimeVerified;
    a_mut.apple_sunrise_bluetooth = FieldEvidence::Unknown;
    auto b_after_a = iokitProfile24B156();
    auto b_mut = b;
    b_mut.apple_oly_hal = FieldEvidence::Unknown;
    b_mut.apple_bthci_uc = FieldEvidence::RuntimeVerified;
    auto a_after_b = iokitProfile22G100();
    return b_after_a.profile_verified == FieldEvidence::Unknown &&
           b_after_a.apple_sunrise_bluetooth == FieldEvidence::Unknown &&
           a_after_b.apple_oly_hal == FieldEvidence::StaticObserved &&
           a_after_b.apple_bthci_uc == FieldEvidence::StaticObserved &&
           a_after_b.profile_verified == FieldEvidence::Unknown;
  });

  run("BluetoothIOKitNoEvidenceInheritanceTest", [] {
    auto a = iokitProfile22G100();
    auto b = iokitProfile24B156();
    return a.apple_sunrise_bluetooth == FieldEvidence::StaticObserved &&
           b.apple_sunrise_bluetooth == FieldEvidence::Unknown &&
           a.hw[4].evidence != FieldEvidence::Unknown &&
           b.hw[4].evidence == FieldEvidence::Unknown &&
           b.hw[5].evidence == FieldEvidence::Unknown &&
           b.apple_bthci_uc == FieldEvidence::Unknown &&
           b.userclient_ioserviceopen_binding_confirmed == FieldEvidence::Unknown &&
           !isRuntimeVerified(a.profile_verified) &&
           !isRuntimeVerified(b.profile_verified);
  });

  run("BluetoothIOKitMockCannotPromoteEvidenceTest", [] {
    auto a = iokitProfile22G100();
    auto b = iokitProfile24B156();
    for (auto e : {FieldEvidence::Unknown, FieldEvidence::StaticObserved,
                   FieldEvidence::SourceConfirmed}) {
      if (mockObservation(e) != e || mockObservation(e) == FieldEvidence::RuntimeVerified)
        return false;
    }
    return !isRuntimeVerified(mockObservation(a.profile_verified)) &&
           !isRuntimeVerified(mockObservation(b.profile_verified)) &&
           !mayCreateService(a) && !mayCreateService(b);
  });

  run("BluetoothIOKitUnknownUserClientTest", [] {
    auto a = iokitProfile22G100();
    auto b = iokitProfile24B156();
    return a.apple_bthci_uc == FieldEvidence::StaticObserved &&
           a.apple_btmgmt_uc == FieldEvidence::StaticObserved &&
           a.userclient_ioserviceopen_binding_confirmed == FieldEvidence::Unknown &&
           a.runtime_registry_verified == FieldEvidence::Unknown &&
           b.apple_bthci_uc == FieldEvidence::Unknown &&
           b.apple_btmgmt_uc == FieldEvidence::Unknown &&
           b.apple_bluetooth_module_user_client == FieldEvidence::Unknown &&
           b.apple_converged_ipc_user_client == FieldEvidence::Unknown &&
           b.userclient_ioserviceopen_binding_confirmed == FieldEvidence::Unknown;
  });

  run("BluetoothIOKitNoUnverifiedServiceCreationTest", [] {
    auto a = iokitProfile22G100();
    auto b = iokitProfile24B156();
    return !a.may_create_unverified_service && !b.may_create_unverified_service &&
           !mayCreateService(a) && !mayCreateService(b);
  });

  // ---- New R117.1.3.4A Vendor mock semantics tests ----

  run("BluetoothVendorMockSemanticsTest", [] {
    auto t = vendorTable24B156();
    for (uint16_t op : {0xfc01, 0xfce2, 0xfe29, 0xfe37, 0xfe3b}) {
      size_t n = 9;
      if (op == 0xfe37) n = 12;
      if (op == 0xfe3b) n = 1;
      auto r = dispatchVendor(t, op, nullptr, n);
      if (r.disposition != VendorDisposition::UpstreamReferenceMock) return false;
      if (r.command_complete || r.status != 0xFF) return false;
      if (!r.unconfirmed || std::string(r.unconfirmed).empty()) return false;
    }
    auto r29 = dispatchVendor(t, 0xfe29, nullptr, 9);
    return r29.upstream_source_branch_confirmed && r29.upstream_state_change_confirmed &&
           r29.confirmed_min_param_length && *r29.confirmed_min_param_length == 9;
  });

  run("BluetoothVendorNoFakeCompleteTest", [] {
    for (const auto& table : {vendorTable22G100(), vendorTable24B156()}) {
      for (const auto& c : table) {
        if (c.command_complete || c.status == 0x00) return false;
      }
      for (uint16_t op = 0; op < 3; ++op) {
        auto r = dispatchVendor(table, op, nullptr, 9);
        if (r.command_complete || r.status == 0x00) return false;
      }
    }
    return true;
  });

  run("BluetoothVendor22G100IsolationTest", [] {
    auto t = vendorTable22G100();
    auto e29 = findVendorCommand(t, 0xfe29);
    auto e2a = findVendorCommand(t, 0xff2a);
    bool ok = e29 && e2a && e29->name == std::string("BD_VSC_HP_EDR_HDR") &&
              e29->index && *e29->index == 95 && e29->handler &&
              *e29->handler == 0x10016acc0 && e29->payload_length &&
              *e29->payload_length == 3 &&
              e29->disposition == VendorDisposition::Unsupported &&
              e2a->name == std::string("BD_VSC_WRITE_HI_PRIO_CONN") &&
              e2a->index && *e2a->index == 4 && e2a->handler &&
              *e2a->handler == 0x100163624 && e2a->payload_length &&
              *e2a->payload_length == 3 &&
              e2a->disposition == VendorDisposition::Unsupported;
    for (uint16_t op : {0xfc01, 0xfce2, 0xfe37, 0xfe3b}) {
      auto r = dispatchVendor(t, op, nullptr, 9);
      if (r.disposition != VendorDisposition::Rejected || r.status != 0x01 ||
          r.evidence != VendorEvidence::Unknown) ok = false;
    }
    return ok;
  });

  run("BluetoothVendor24B156ReferenceOnlyTest", [] {
    auto t = vendorTable24B156();
    auto fc = dispatchVendor(t, 0xfc01, nullptr, 6);
    auto fc2 = dispatchVendor(t, 0xfce2, nullptr, 3);
    auto fc2ok = dispatchVendor(t, 0xfce2, nullptr, 4);
    auto fe3b = dispatchVendor(t, 0xfe3b, nullptr, 1);
    return fc.disposition == VendorDisposition::UpstreamReferenceMock &&
           fc.upstream_state_change_confirmed &&
           fc2.disposition == VendorDisposition::Rejected && fc2.status == 0x12 &&
           fc2ok.confirmed_min_param_length &&
           *fc2ok.confirmed_min_param_length == 4 &&
           fc2ok.confirmed_max_param_length && *fc2ok.confirmed_max_param_length == 251 &&
           fe3b.upstream_source_branch_confirmed && !fe3b.command_complete &&
           fe3b.status == 0xFF;
  });

  run("BluetoothVendorUnknownEvidenceTest", [] {
    auto t22 = vendorTable22G100();
    auto t24 = vendorTable24B156();
    for (uint16_t op : {0xfc01, 0xfce2, 0xfe37, 0xfe3b}) {
      auto r = dispatchVendor(t22, op, nullptr, 9);
      if (r.evidence != VendorEvidence::Unknown ||
          r.disposition == VendorDisposition::UpstreamReferenceMock)
        return false;
    }
    auto r24 = dispatchVendor(t24, 0xdead, nullptr, 9);
    return r24.disposition == VendorDisposition::Rejected && r24.status == 0x01 &&
           r24.command_complete == false;
  });

  // ---- New R117.1.3.4A Transport gate tests ----

  run("BluetoothTransportRequiresAuthorizationTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    ExperimentAuthorization none;
    MockH4Transport t;
    auto r = t.openEndpoints(profile, g, none, mockPolicy(), 1);
    return r.route == TransportRoute::Rejected && !t.open_in && !t.open_out &&
           !t.in_fd_open && !t.out_fd_open && !t.worker_running && t.leaked_fds == 0 &&
           !t.writeCommandFrame(profile, g, none, 1);
  });

  run("BluetoothTransportRejectsRevokedAuthorizationTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    auto auth = g.issueMockAuthorization(profile, 11);
    g.revoke(auth);
    MockH4Transport t;
    auto r = t.openEndpoints(profile, g, auth, mockPolicy(), 1);
    return r.route == TransportRoute::Rejected && !t.worker_running &&
           !t.open_in && !t.open_out && !t.in_fd_open && !t.out_fd_open;
  });

  run("BluetoothTransportAuthorizationRevocationTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    auto auth = g.issueMockAuthorization(profile, 12);
    MockH4Transport t;
    auto r = t.openEndpoints(profile, g, auth, mockPolicy(), 1);
    bool ran = r.route == TransportRoute::IsolatedMock &&
               t.writeCommandFrame(profile, g, auth, 1) && t.writes == 1;
    g.revoke(auth);
    bool after_ok = !t.writeCommandFrame(profile, g, auth, 1);
    bool stopped = !t.worker_running && !t.open_in && !t.open_out &&
                   !t.in_fd_open && !t.out_fd_open;
    bool no_more_io = !t.writeEventFrame(profile, g, auth, 1) &&
                      t.writes == 1 && t.reads == 0;
    return ran && after_ok && stopped && no_more_io;
  });

  run("BluetoothTransportUnknownBuildTest", [] {
    BluetoothExperimentalGate g;
    BluetoothBuildProfile unknown;
    ExperimentAuthorization none;
    MockH4Transport t;
    auto r = t.openEndpoints(unknown, g, none, mockPolicy(), 1);
    TransportOpenPolicy realPolicy;
    realPolicy.allow_mock_transport = true;
    realPolicy.allow_real_device = true;
    auto profile = p22();
    auto auth = g.issueMockAuthorization(profile, 13);
    auto rr = t.openEndpoints(profile, g, auth, realPolicy, 1);
    return !unknown.valid && r.route == TransportRoute::Rejected &&
           rr.route == TransportRoute::Rejected && !t.worker_running &&
           !g.productionH4Allowed(unknown);
  });

  run("BluetoothTransportGenerationInvalidationTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    auto auth = g.issueMockAuthorization(profile, 14);
    MockH4Transport t;
    auto r = t.openEndpoints(profile, g, auth, mockPolicy(), 7);
    bool opened = r.route == TransportRoute::IsolatedMock &&
                  t.writeCommandFrame(profile, g, auth, 7);
    bool stale = !t.writeCommandFrame(profile, g, auth, 8);
    return opened && stale && !t.worker_running && !t.open_in && !t.open_out &&
           !t.in_fd_open && !t.out_fd_open;
  });

  run("BluetoothTransportProductionGateIsolationTest", [] {
    BluetoothExperimentalGate g;
    auto a = p22();
    auto b = p24();
    bool before = g.productionH4Allowed(a);
    auto auth = g.issueMockAuthorization(a, 15);
    MockH4Transport t;
    TransportOpenPolicy policy = mockPolicy();
    auto mock = t.openEndpoints(a, g, auth, policy, 1);
    bool after_open = g.productionH4Allowed(a);
    g.revoke(auth);
    bool after_revoke = g.productionH4Allowed(a);
    // 24B156 selects only the production path, never the 22G100 mock authorization.
    auto bopen = t.openEndpoints(b, g, auth, policy, 1);
    bool prod_b = g.productionH4Allowed(b);
    return !before && mock.route == TransportRoute::IsolatedMock &&
           !after_open && !after_revoke && prod_b &&
           bopen.route == TransportRoute::ProductionUpstreamSelected &&
           !t.open_in && !t.open_out && !t.worker_running;
  });

  run("BluetoothTransportOpenRollbackTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    auto auth = g.issueMockAuthorization(profile, 16);
    MockH4Transport t;
    auto r = t.openEndpoints(profile, g, auth, mockPolicy(), 1, false, true);
    return r.route == TransportRoute::Rejected && r.first_endpoint_rolled_back &&
           !t.open_in && !t.open_out && !t.in_fd_open && !t.out_fd_open &&
           !t.worker_running && t.leaked_fds == 0;
  });

  run("BluetoothNoEndpointWithoutAuthorizationTest", [] {
    BluetoothExperimentalGate g;
    auto profile = p22();
    ExperimentAuthorization none;
    MockH4Transport t;
    TransportOpenPolicy closed;  // mock transport not enabled
    auto a = t.openEndpoints(profile, g, none, closed, 1);
    auto b = t.openEndpoints(profile, g, none, mockPolicy(), 1);
    return a.route == TransportRoute::Rejected && b.route == TransportRoute::Rejected &&
           !t.worker_running && t.leaked_fds == 0 && t.writes == 0 && t.reads == 0;
  });

  // ---- New R117.1.3.4A HCI UNKNOWN inventory tests ----

  run("BluetoothHCIUnknownCommandInventoryTest", [] {
    auto m = hciInitMatrix22G100();
    bool bufv2 = false, pal = false, cis = false;
    int switch_only = 0;
    for (const auto& x : m) {
      std::string n = x.name;
      if (n == "LE Read Buffer Size V2") bufv2 = true;
      if (n == "LE Read Periodic Advertising List Size") pal = true;
      if (n == "LE Set Host Feature CIS") cis = true;
      if (n.rfind("UNKNOWN_22G100_SWITCH_", 0) == 0) ++switch_only;
      if (x.classification == InitClass::SafeUnsupported) return false;
      if (x.classification == InitClass::Unknown && x.failure_blocks_init != FailureBlocksInit::Unknown)
        return false;
    }
    return bufv2 && pal && cis && switch_only == 9;
  });

  run("BluetoothHCIOpcodeEvidenceTest", [] {
    auto m = hciInitMatrix22G100();
    for (const auto& x : m) {
      if (x.opcode_evidence_confirmed && !x.opcode) return false;
      if (x.opcode && !x.opcode_evidence_confirmed) return false;
      std::string n = x.name;
      if (n == "LE Read Buffer Size V2" || n == "LE Read Periodic Advertising List Size" ||
          n == "LE Set Host Feature CIS") {
        if (x.opcode || x.opcode_evidence_confirmed) return false;
      }
    }
    return true;
  });

  run("BluetoothHCINoGuessedOpcodeTest", [] {
    auto m = hciInitMatrix22G100();
    for (const auto& x : m) {
      std::string n = x.name;
      if (n == "LE Read Buffer Size V2" && x.opcode) return false;
      if (n == "LE Read Periodic Advertising List Size" && x.opcode) return false;
      if (n == "LE Set Host Feature CIS" && x.opcode) return false;
    }
    return true;
  });

  run("BluetoothHCIPotentialBlockingCommandTest", [] {
    auto m = hciInitMatrix22G100();
    int unknown_count = 0;
    for (const auto& x : m) {
      if (x.classification == InitClass::Unknown) {
        ++unknown_count;
        if (x.failure_blocks_init != FailureBlocksInit::Unknown) return false;
        if (x.fake_success_forbidden != true) return false;
      }
      if (x.classification == InitClass::SafeUnsupported && x.failure_blocks_init != FailureBlocksInit::No)
        return false;
    }
    return unknown_count >= 12;
  });

  run("BluetoothHCINoFakeSuccessTest", [] {
    auto m = hciInitMatrix22G100();
    for (const auto& x : m) {
      if (!x.fake_success_forbidden) return false;
      if (x.classification == InitClass::Unknown &&
          std::string(x.response_structure) != "UNKNOWN")
        return false;
    }
    return true;
  });

  // ---- New R117.1.3.4A BluetoothManager mock tests ----

  run("BluetoothManagerRequestAcceptedTest", [] {
    BluetoothManagerModel m;
    m.kernel_gate_open = true;
    m.available = true;
    m.client_entitlement = true;
    auto r = m.requestSetPowered(false);
    return r == ManagerRequestDisposition::RequestAccepted &&
           m.last_requested_power == false;
  });

  run("BluetoothManagerStateNotImmediatelyChangedTest", [] {
    BluetoothManagerModel m;
    m.kernel_gate_open = true;
    m.available = true;
    m.client_entitlement = true;
    m.powered = true;
    auto r = m.requestSetPowered(false);
    return r == ManagerRequestDisposition::RequestAccepted && m.powered == true;
  });

  run("BluetoothManagerAsyncCompletionUnknownTest", [] {
    BluetoothManagerModel m;
    m.kernel_gate_open = true;
    m.available = true;
    m.client_entitlement = true;
    m.powered = true;
    auto r = m.requestSetPowered(false);
    return r == ManagerRequestDisposition::RequestAccepted &&
           m.async_completion_unknown && !m.callback_generated;
  });

  run("BluetoothManagerGateClosedNoOpTest", [] {
    BluetoothManagerModel m;
    m.kernel_gate_open = false;
    m.powered = true;
    auto r = m.requestSetPowered(false);
    return r == ManagerRequestDisposition::SafeNoOpGateClosed &&
           m.powered && !m.callback_generated && !m.async_completion_unknown &&
           !m.last_requested_power;
  });

  run("BluetoothManagerNoFakePowerOffTest", [] {
    BluetoothManagerModel m;
    m.kernel_gate_open = true;
    m.available = true;
    m.client_entitlement = true;
    m.powered = true;
    auto r = m.requestSetPowered(false);
    bool not_off = r == ManagerRequestDisposition::RequestAccepted && m.powered;
    m.observePowerState(false);
    return not_off && !m.powered && !m.callback_generated;
  });

  std::printf("SUMMARY total=%d passed=%d failed=%d mode=MOCK_ONLY\n",
              g_total, g_total - g_failed, g_failed);
  return g_failed == 0 ? 0 : 1;
}
