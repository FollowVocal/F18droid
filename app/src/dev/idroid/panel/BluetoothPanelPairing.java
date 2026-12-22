// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.bluetooth.BluetoothDevice;
import android.net.LocalSocket;

/**
 * R117.1.3.3 adapter seam between the restored upstream BluetoothLink and the
 * restored BluetoothPairing implementation. BluetoothPairing implements this;
 * BluetoothLink uses only this contract.
 */
interface BluetoothPanelPairing {
    BluetoothDiscovery.AudioPeers<BluetoothDevice> audio();
    void stopCarInquiry();
    void startCarInquiry(LocalSocket controller);
    void select(LocalSocket socket, byte[] request, long requestedAt);
    void request(LocalSocket socket);
    Object delegate();
}