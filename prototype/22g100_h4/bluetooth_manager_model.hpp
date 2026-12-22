// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.3.4A isolated MOCK/design prototype. NOT linked into ikernel or audio/Bluetooth frameworks.
// BluetoothManager(IMP/XPC/entitlement/async) semantics are not verified on device.
#pragma once

namespace idroid::bluetooth::r117_1_3_4 {

enum class ManagerRequestDisposition {
  RequestAccepted,      // request accepted by model only; NOT proof of power change
  RequestRejected,      // unavailable or missing entitlement assumption
  SafeNoOpGateClosed    // kern.idroid.bluetooth closed: must not touch native bluetoothd
};

// Pure MOCK model. setPowered never mutates powered and never synthesises a callback.
class BluetoothManagerModel {
 public:
  bool available = true;
  bool powered = false;
  bool client_entitlement = false;   // entitlement not confirmed -> reject when gate open
  bool kernel_gate_open = false;     // kern.idroid.bluetooth closed in production
  bool async_completion_unknown = false;
  bool callback_generated = false;
  bool last_requested_power = false;

  ManagerRequestDisposition requestSetPowered(bool on) {
    if (!kernel_gate_open) return ManagerRequestDisposition::SafeNoOpGateClosed;
    if (!available || !client_entitlement) return ManagerRequestDisposition::RequestRejected;
    // Real IMP/XPC may complete asynchronously or not at all. The model records
    // only that the request was accepted; it does not change powered or fire a callback.
    last_requested_power = on;
    async_completion_unknown = true;
    return ManagerRequestDisposition::RequestAccepted;
  }

  // State changes only when an actual observation is supplied (future device evidence).
  void observePowerState(bool observed_powered) {
    powered = observed_powered;
    async_completion_unknown = false;
  }
};

}  // namespace idroid::bluetooth::r117_1_3_4
