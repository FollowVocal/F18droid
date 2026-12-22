// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.IOException;

/**
 * Adapter around the restored upstream BluetoothLeScanner path.
 *
 * Kept as a separate class so BluetoothLink's public connection/message
 * implementation stays small and can be checked independently from Android's
 * concrete scan callback types. The callback byte format is upstream
 * BluetoothDiscovery.record(...) unchanged.
 */
final class BluetoothLeHost {
    private BluetoothLeHost() { }

    static android.bluetooth.le.BluetoothLeScanner scanner(Context c) {
        try {
            android.bluetooth.BluetoothAdapter adapter = BluetoothLink.adapter(c);
            return adapter != null && adapter.isEnabled() ? adapter.getBluetoothLeScanner() : null;
        } catch (RuntimeException e) {
            return null;  // permission revoked, or the Bluetooth service stopped
        }
    }

    static void scan(final BluetoothLink owner, final Context activity, final FileDescriptor fd,
                     final StructPollfd[] fds,
                     final BluetoothDiscovery.Peers<BluetoothPanelPeripheral> peers)
            throws ErrnoException {
        android.bluetooth.le.BluetoothLeScanner scanner = scanner(activity);
        if (scanner == null || owner.isClosed()) return;
        class Reports extends android.bluetooth.le.ScanCallback {
            volatile boolean stopped;

            @Override public void onScanFailed(int error) {
                if (owner.isClosed() || stopped) return;
                android.util.Log.w("iDroidBluetooth", "BLE scan failed " + error);
                BluetoothLink.shutdown(fd);
            }

            @Override public void onScanResult(int type, android.bluetooth.le.ScanResult result) {
                if (owner.isClosed() || stopped) return;
                try {
                    android.bluetooth.le.ScanRecord record = result.getScanRecord();
                    BluetoothDevice device = result.getDevice();
                    if (record == null || device == null) return;
                    int addressType = android.os.Build.VERSION.SDK_INT >= 35
                            ? device.getAddressType() : 0;
                    byte[] packet = BluetoothDiscovery.record(
                            android.net.MacAddress.fromString(device.getAddress()).toByteArray(),
                            addressType, result.isConnectable(), result.getRssi(), record.getBytes());
                    if (packet == null) return;
                    synchronized (owner) {
                        if (owner.isClosed() || stopped || !owner.leOwns(fd)) return;
                        if (Os.write(fd, packet, 0, packet.length) == packet.length && result.isConnectable()) {
                            BluetoothPanelPeripheral target = new BluetoothPanelPeripheral(device, record);
                            if (!target.services.isEmpty()) peers.add(packet, target);
                        }
                    }
                } catch (ErrnoException | IOException | RuntimeException ignored) {
                    // Late callback or full socket drops this record; never log device data.
                }
            }
        }
        Reports callback = new Reports();
        long end = SystemClock.elapsedRealtime() + BluetoothDiscovery.SCAN_MS;
        try {
            scanner.startScan(callback);
            long left = end - SystemClock.elapsedRealtime();
            if (left > 0 && !owner.isClosed()) Os.poll(fds, (int) left);
        } finally {
            callback.stopped = true;
            scanner.stopScan(callback);
        }
    }
}