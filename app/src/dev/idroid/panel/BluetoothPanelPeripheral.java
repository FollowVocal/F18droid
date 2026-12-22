// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.ScanRecord;
import android.os.ParcelUuid;

import java.util.ArrayList;
import java.util.List;

/** One connectable LE sighting retained for GATT selection (upstream Peripheral model). */
final class BluetoothPanelPeripheral {
    final BluetoothDevice device;
    final List<ParcelUuid> services = new ArrayList<>();

    BluetoothPanelPeripheral(BluetoothDevice device, ScanRecord record) {
        this.device = device;
        if (record.getServiceUuids() != null) {
            for (ParcelUuid id : record.getServiceUuids()) {
                if (BluetoothAttributes.custom(id.getUuid())) services.add(id);
            }
        }
    }
}