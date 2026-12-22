// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * LEGACY / TRANSITION: R117.1.1 BluetoothHostBridge (not the upstream architecture).
 *
 * R117.1.3.3 keeps this file only for the existing read-only ConnectivityActivity UI.
 * The upstream BluetoothLink is the sole Host protocol entry and the only owner of
 * Android BLE/Classic/Pairing/GATT operations. This bridge no longer registers a
 * receiver or scanner, never starts discovery, pairing or GATT, and exposes only
 * adapter/bond read-only state. It is not deleted yet; removal waits for device
 * verification of the upstream Host path.
 */
final class BluetoothHostBridge {
    private static final String TAG = "iDroidBtBridge";
    static final String ARCHITECTURE = "LEGACY_TRANSITION_READ_ONLY";
    static final BluetoothHostState state = new BluetoothHostState();

    interface Listener {
        void onDevice(DeviceInfo device, boolean le);
        void onScanFinished();
        void onError(String error);
    }

    static final class DeviceInfo {
        final String address;
        final String name;
        final int bondState;
        final int rssi;
        final int type;

        DeviceInfo(String address, String name, int bondState, int rssi, int type) {
            this.address = address == null ? "" : address;
            this.name = name == null ? "" : name;
            this.bondState = bondState;
            this.rssi = rssi;
            this.type = type;
        }

        String line() {
            return address + "\t" + name + "\t" + BluetoothHostState.bondName(bondState)
                    + "\t" + rssi + "\t" + type;
        }
    }

    private BluetoothHostBridge() { }

    static boolean supported(Context c) {
        if (Build.VERSION.SDK_INT < 31 || c == null) return false;
        try {
            BluetoothManager bm = c.getSystemService(BluetoothManager.class);
            return bm != null && bm.getAdapter() != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean permitted(Context c) {
        return supported(c)
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                        == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        == PackageManager.PERMISSION_GRANTED;
    }

    static BluetoothAdapter adapter(Context c) {
        if (!permitted(c)) return null;
        try {
            BluetoothManager bm = c.getSystemService(BluetoothManager.class);
            return bm == null ? null : bm.getAdapter();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Read-only poll of adapter + bonded state; no scan is ever started. */
    static String refreshSnapshot(Context c) {
        updateAdapter(c);
        updateBonds(c);
        return state.snapshot();
    }

    private static void updateAdapter(Context c) {
        BluetoothAdapter adapter = adapter(c);
        if (adapter == null) return;
        try {
            state.setAdapterState(adapter.getState());
        } catch (SecurityException e) {
            state.gattError("permission");
        }
    }

    private static void updateBonds(Context c) {
        pairedDevices(c);
    }

    static List<DeviceInfo> pairedDevices(Context c) {
        List<DeviceInfo> out = new ArrayList<>();
        BluetoothAdapter adapter = adapter(c);
        if (adapter == null) return out;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return out;
            for (BluetoothDevice d : bonded) {
                if (d == null) continue;
                int bond = d.getBondState();
                state.onBondChanged(d.getAddress(), bond);
                out.add(new DeviceInfo(d.getAddress(), safeName(d), bond, 0, d.getType()));
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Bonded device enumeration denied");
        }
        return out;
    }

    private static String safeName(BluetoothDevice d) {
        try { return d.getName(); } catch (SecurityException e) { return ""; }
    }

    /** LEGACY / TRANSITION: pairing belongs to upstream BluetoothPairing; blocked here. */
    static boolean pair(Context c, String address) {
        return false;
        /* historical implementation retained for migration reference only */
    }

    static String bondState(Context c, String address) {
        BluetoothAdapter adapter = adapter(c);
        if (adapter == null || address == null || !BluetoothAdapter.checkBluetoothAddress(address))
            return "unavailable";
        try {
            BluetoothDevice d = adapter.getRemoteDevice(address);
            int bond = d.getBondState();
            state.onBondChanged(address, bond);
            return BluetoothHostState.bondName(bond);
        } catch (RuntimeException e) {
            return "unavailable";
        }
    }

    /** LEGACY / TRANSITION: scans belong to upstream BluetoothLink; blocked here. */
    static boolean startScan(Context c, boolean classic, Listener listener) {
        if (listener != null) listener.onError("legacy_read_only");
        return false;
        /* historical implementation retained for migration reference only */
    }

    /** No legacy scan exists; only end any stale read-only state. */
    static void stopScan() {
        state.endScan();
    }

    /** LEGACY / TRANSITION: GATT belongs to upstream BluetoothGattClient; blocked here. */
    static BluetoothGattClient connectGatt(Context c, String address, Object cb) {
        return null;
        /* historical implementation retained for migration reference only */
    }

    /** Re-checks permissions on resume; never starts any radio operation. */
    static void permissionChanged(Context c) {
        if (!permitted(c)) {
            stopScan();
            state.setAdapterState(BluetoothHostState.STATE_OFF);
        } else {
            refreshSnapshot(c);
        }
    }

    static void shutdown() {
        stopScan();
    }

    /** Pure pairing preconditions, also used by offline policy tests (MOCK). */
    static boolean canPair(boolean supported, boolean adapterOn, boolean permitted, int bondState) {
        return BluetoothHostState.canPair(supported, adapterOn, permitted, bondState);
    }

    /* historical implementation retained for migration reference only
    // Old R117.1.1 bridge operations, all disabled in R117.1.3.3:
    // adapter.startDiscovery(); adapter.getBluetoothLeScanner(); device.createBond();
    // BluetoothGattClient.disconnectCurrent();
    */
}