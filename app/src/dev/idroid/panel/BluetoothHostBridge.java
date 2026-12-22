// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
 * R117.1.3.1 keeps this file only for the existing read-only ConnectivityActivity UI.
 * The new Host endpoint is {@link BluetoothLink}; active scan/pair/GATT entry points below
 * are deliberately blocked so the two Bluetooth implementations cannot run in parallel.
 * Do not add new BLE/Classic functionality here; migration is tracked in
 * R117.1.3.1-LEGACY-BRIDGE.md.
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

    private static BroadcastReceiver classicReceiver;
    private static BluetoothLeScanner leScanner;
    private static ScanCallback leCallback;
    private static Listener activeListener;
    private static Context activeApp;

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

    /** Polls adapter + bonded state once; caller must already hold the permissions. */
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
        BluetoothAdapter adapter = adapter(c);
        if (adapter == null) return;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return;
            for (BluetoothDevice d : bonded) {
                if (d != null) state.onBondChanged(d.getAddress(), d.getBondState());
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Bonded device enumeration denied");
        }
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

    /** LEGACY / TRANSITION: pairing is not part of R117.1.3.1 and is blocked. */
    static boolean pair(Context c, String address) {
        return false;
        /* historical implementation retained for migration reference only
        BluetoothAdapter adapter = adapter(c);
        if (adapter == null || address == null || !BluetoothAdapter.checkBluetoothAddress(address))
            return false;
        if (!state.adapterOn()) return false;
        try {
            BluetoothDevice device = adapter.getRemoteDevice(address);
            int current = device.getBondState();
            if (current == BluetoothDevice.BOND_BONDED) {
                state.onBondChanged(address, current);
                return true;
            }
            boolean started = device.createBond();
            if (started) state.onBondChanged(address, BluetoothDevice.BOND_BONDING);
            return started;
        } catch (RuntimeException e) {
            Log.w(TAG, "Pairing request failed");
            return false;
        }
        */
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

    /** LEGACY / TRANSITION: blocked in R117.1.3.1; new scans belong to BluetoothLink. */
    static boolean startScan(Context c, boolean classic, Listener listener) {
        if (listener != null) listener.onError("legacy_read_only");
        return false;
        /* historical implementation retained for migration reference only
        if (!permitted(c)) {
            if (listener != null) listener.onError("permission");
            return false;
        }
        BluetoothAdapter adapter = adapter(c);
        if (adapter == null) {
            if (listener != null) listener.onError("unsupported");
            return false;
        }
        try {
            state.setAdapterState(adapter.getState());
        } catch (SecurityException e) {
            if (listener != null) listener.onError("permission");
            return false;
        }
        if (!state.adapterOn()) {
            if (listener != null) listener.onError("adapter_off");
            return false;
        }
        stopScan();
        activeApp = c.getApplicationContext();
        activeListener = listener;
        if (classic) return startClassicScan(activeApp, adapter);
        return startLeScan(adapter);
        */
    }

    private static boolean startClassicScan(Context app, BluetoothAdapter adapter) {
        try {
            classicReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (intent == null || intent.getAction() == null) return;
                    if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(intent.getAction())) {
                        finishScan();
                        return;
                    }
                    if (!BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) return;
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d == null) return;
                    short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (short) 0);
                    int bond;
                    try { bond = d.getBondState(); } catch (SecurityException e) { bond = BluetoothDevice.BOND_NONE; }
                    state.onBondChanged(d.getAddress(), bond);
                    Listener l = activeListener;
                    if (l != null) l.onDevice(new DeviceInfo(d.getAddress(), safeName(d), bond, rssi, d.getType()), false);
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(BluetoothDevice.ACTION_FOUND);
            f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
            if (Build.VERSION.SDK_INT >= 33)
                app.registerReceiver(classicReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            else
                app.registerReceiver(classicReceiver, f);
            state.beginScan(true);
            if (!adapter.startDiscovery()) {
                finishScan();
                if (activeListener != null) activeListener.onError("discovery_failed");
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            finishScan();
            if (activeListener != null) activeListener.onError("permission");
            return false;
        }
    }

    private static boolean startLeScan(BluetoothAdapter adapter) {
        try {
            leScanner = adapter.getBluetoothLeScanner();
            if (leScanner == null) {
                if (activeListener != null) activeListener.onError("ble_unavailable");
                return false;
            }
            leCallback = new ScanCallback() {
                @Override public void onScanResult(int callbackType, ScanResult result) {
                    if (result == null || result.getDevice() == null) return;
                    BluetoothDevice d = result.getDevice();
                    int bond;
                    try { bond = d.getBondState(); } catch (SecurityException e) { bond = BluetoothDevice.BOND_NONE; }
                    state.onBondChanged(d.getAddress(), bond);
                    Listener l = activeListener;
                    if (l != null) l.onDevice(new DeviceInfo(d.getAddress(), safeName(d), bond,
                            result.getRssi(), d.getType()), true);
                }

                @Override public void onScanFailed(int errorCode) {
                    Listener l = activeListener;
                    finishScan();
                    if (l != null) l.onError("le_scan_failed_" + errorCode);
                }
            };
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            state.beginScan(false);
            leScanner.startScan(null, settings, leCallback);
            return true;
        } catch (RuntimeException e) {
            finishScan();
            if (activeListener != null) activeListener.onError("permission");
            return false;
        }
    }

    static void stopScan() {
        Listener l = activeListener;
        BluetoothAdapter adapter = activeApp == null ? null : adapter(activeApp);
        try {
            if (adapter != null && adapter.isDiscovering()) adapter.cancelDiscovery();
        } catch (RuntimeException ignored) { }
        if (leScanner != null && leCallback != null) {
            try { leScanner.stopScan(leCallback); } catch (RuntimeException ignored) { }
        }
        unregisterClassic();
        leScanner = null;
        leCallback = null;
        state.endScan();
        if (l != null) {
            activeListener = null;
            l.onScanFinished();
        }
    }

    private static void finishScan() {
        Listener l = activeListener;
        activeListener = null;
        BluetoothAdapter adapter = activeApp == null ? null : adapter(activeApp);
        try {
            if (adapter != null && adapter.isDiscovering()) adapter.cancelDiscovery();
        } catch (RuntimeException ignored) { }
        unregisterClassic();
        state.endScan();
        if (l != null) l.onScanFinished();
    }

    private static void unregisterClassic() {
        BroadcastReceiver r = classicReceiver;
        classicReceiver = null;
        if (r != null && activeApp != null) {
            try { activeApp.unregisterReceiver(r); } catch (RuntimeException ignored) { }
        }
    }

    static BluetoothGattClient connectGatt(Context c, String address, BluetoothGattClient.Callback cb) {
        if (cb != null) cb.onError("legacy_read_only");
        return null;
        /* historical implementation retained for migration reference only
        if (!permitted(c)) {
            if (cb != null) cb.onError("permission");
            return null;
        }
        BluetoothAdapter adapter = adapter(c);
        if (adapter == null || address == null || !BluetoothAdapter.checkBluetoothAddress(address))
            return null;
        updateAdapter(c);
        if (!state.adapterOn()) {
            if (cb != null) cb.onError("adapter_off");
            return null;
        }
        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(address);
        } catch (RuntimeException e) {
            return null;
        }
        return BluetoothGattClient.connect(c, device, cb);
        */
    }

    /** Re-checks permissions on resume: revoked access immediately drops scans/GATT state. */
    static void permissionChanged(Context c) {
        if (!permitted(c)) {
            stopScan();
            BluetoothGattClient.disconnectCurrent();
            state.setAdapterState(BluetoothHostState.STATE_OFF);
        } else {
            refreshSnapshot(c);
        }
    }

    static void shutdown() {
        stopScan();
        BluetoothGattClient.disconnectCurrent();
        activeListener = null;
        activeApp = null;
    }

    /** Pure pairing preconditions, also used by offline policy tests (MOCK). */
    static boolean canPair(boolean supported, boolean adapterOn, boolean permitted, int bondState) {
        return BluetoothHostState.canPair(supported, adapterOn, permitted, bondState);
    }
}