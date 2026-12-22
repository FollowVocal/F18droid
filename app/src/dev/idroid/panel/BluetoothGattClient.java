// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;

/**
 * Minimal BLE GATT client (R117.1.1): connect/disconnect, service enumeration,
 * characteristic/descriptor read/write, notifications and exception recovery.
 * Uses API 33+ byte[] callbacks when available and legacy callbacks on API 31/32.
 * No CarPlay, audio or BLE advertising is involved.
 */
final class BluetoothGattClient {
    private static final String TAG = "iDroidGatt";
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static BluetoothGattClient current;

    interface Callback {
        void onConnection(boolean connected, String error);
        void onServices(UUID[] services);
        void onCharacteristic(UUID service, UUID characteristic, byte[] value);
        void onDescriptor(UUID service, UUID characteristic, UUID descriptor, byte[] value);
        void onError(String error);
    }

    private final Context app;
    private final String address;
    private final Callback listener;
    private BluetoothGatt gatt;
    private boolean closed;

    private BluetoothGattClient(Context app, String address, Callback callback) {
        this.app = app;
        this.address = address;
        this.listener = callback;
    }

    static BluetoothGattClient connect(Context context, BluetoothDevice device, Callback callback) {
        disconnectCurrent();
        BluetoothGattClient client = new BluetoothGattClient(context.getApplicationContext(),
                device.getAddress(), callback);
        current = client;
        BluetoothHostBridge.state.gattConnecting(device.getAddress());
        try {
            client.gatt = device.connectGatt(client.app, false, client.gattCallback,
                    BluetoothDevice.TRANSPORT_LE);
            if (client.gatt == null) client.fail("connect_failed");
        } catch (RuntimeException e) {
            client.fail("permission");
        }
        return client;
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("connection_status_" + status);
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                BluetoothHostBridge.state.gattConnecting(address);
                if (listener != null) listener.onConnection(true, null);
                try {
                    if (!g.discoverServices()) fail("service_discovery_failed");
                    else BluetoothHostBridge.state.gattDiscovering();
                } catch (RuntimeException e) {
                    fail("permission");
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                BluetoothHostBridge.state.gattDisconnected();
                closeGatt();
                if (listener != null) listener.onConnection(false, null);
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("service_discovery_status_" + status);
                return;
            }
            ArrayList<UUID> uuids = new ArrayList<>();
            for (BluetoothGattService s : g.getServices()) {
                if (s != null) uuids.add(s.getUuid());
            }
            BluetoothHostBridge.state.gattReady();
            if (listener != null) listener.onServices(uuids.toArray(new UUID[0]));
        }

        // API 33+ byte[] callbacks.
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c,
                                                   byte[] value, int status) {
            handleRead(c, value, status);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c,
                                                      byte[] value) {
            handleRead(c, value, BluetoothGatt.GATT_SUCCESS);
        }

        @Override public void onDescriptorRead(BluetoothGatt g, BluetoothGattDescriptor d,
                                               int status, byte[] value) {
            handleDescriptorRead(d, value, status);
        }

        // API 31/32 legacy callbacks (deprecated but still delivered there).
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            handleRead(c, c == null ? null : c.getValue(), status);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            handleRead(c, c == null ? null : c.getValue(), BluetoothGatt.GATT_SUCCESS);
        }

        @Override public void onDescriptorRead(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            handleDescriptorRead(d, d == null ? null : d.getValue(), status);
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) fail("write_status_" + status);
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) fail("descriptor_write_status_" + status);
        }
    };

    private void handleRead(BluetoothGattCharacteristic c, byte[] value, int status) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            fail("read_status_" + status);
            return;
        }
        if (c == null || c.getService() == null) return;
        BluetoothHostBridge.state.gattReady();
        if (listener != null)
            listener.onCharacteristic(c.getService().getUuid(), c.getUuid(),
                    value == null ? new byte[0] : value.clone());
    }

    private void handleDescriptorRead(BluetoothGattDescriptor d, byte[] value, int status) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            fail("descriptor_read_status_" + status);
            return;
        }
        if (d == null || d.getCharacteristic() == null
                || d.getCharacteristic().getService() == null) return;
        if (listener != null)
            listener.onDescriptor(d.getCharacteristic().getService().getUuid(),
                    d.getCharacteristic().getUuid(), d.getUuid(),
                    value == null ? new byte[0] : value.clone());
    }

    private void fail(String error) {
        if (closed) return;
        BluetoothHostBridge.state.gattError(error);
        Log.w(TAG, "GATT error: " + error);
        closeGatt();
        if (listener != null) listener.onError(error);
    }

    private void closeGatt() {
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try { g.close(); } catch (RuntimeException ignored) { }
        }
    }

    boolean discoverServices() {
        BluetoothGatt g = gatt;
        if (g == null) return false;
        try {
            boolean ok = g.discoverServices();
            if (ok) BluetoothHostBridge.state.gattDiscovering();
            else fail("service_discovery_failed");
            return ok;
        } catch (RuntimeException e) {
            fail("permission");
            return false;
        }
    }

    boolean readCharacteristic(UUID serviceUuid, UUID characteristicUuid) {
        BluetoothGattCharacteristic c = find(serviceUuid, characteristicUuid);
        if (c == null || gatt == null) {
            fail("characteristic_not_found");
            return false;
        }
        try {
            boolean ok = gatt.readCharacteristic(c);
            if (!ok) fail("read_start_failed");
            return ok;
        } catch (RuntimeException e) {
            fail("permission");
            return false;
        }
    }

    boolean writeCharacteristic(UUID serviceUuid, UUID characteristicUuid, byte[] value, int writeType) {
        BluetoothGattCharacteristic c = find(serviceUuid, characteristicUuid);
        if (c == null || gatt == null) {
            fail("characteristic_not_found");
            return false;
        }
        try {
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = gatt.writeCharacteristic(c, value,
                        writeType) == BluetoothStatusCodes.SUCCESS;
            } else {
                c.setWriteType(writeType);
                ok = c.setValue(value) && gatt.writeCharacteristic(c);
            }
            if (!ok) fail("write_start_failed");
            return ok;
        } catch (RuntimeException e) {
            fail("permission");
            return false;
        }
    }

    boolean setNotifications(UUID serviceUuid, UUID characteristicUuid, boolean enable) {
        BluetoothGattCharacteristic c = find(serviceUuid, characteristicUuid);
        if (c == null || gatt == null) {
            fail("characteristic_not_found");
            return false;
        }
        try {
            boolean ok = gatt.setCharacteristicNotification(c, enable);
            if (!ok) {
                fail("notification_start_failed");
                return false;
            }
            BluetoothGattDescriptor d = c.getDescriptor(CCCD);
            if (d == null) return true;  // characteristic may be indicate-only without CCCD
            byte[] value = enable ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = gatt.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS;
            } else {
                ok = d.setValue(value) && gatt.writeDescriptor(d);
            }
            if (!ok) fail("descriptor_write_start_failed");
            return ok;
        } catch (RuntimeException e) {
            fail("permission");
            return false;
        }
    }

    boolean readDescriptor(UUID serviceUuid, UUID characteristicUuid, UUID descriptorUuid) {
        BluetoothGattCharacteristic c = find(serviceUuid, characteristicUuid);
        BluetoothGattDescriptor d = c == null ? null : c.getDescriptor(descriptorUuid);
        if (d == null || gatt == null) {
            fail("descriptor_not_found");
            return false;
        }
        try {
            boolean ok = gatt.readDescriptor(d);
            if (!ok) fail("descriptor_read_start_failed");
            return ok;
        } catch (RuntimeException e) {
            fail("permission");
            return false;
        }
    }

    boolean writeDescriptor(UUID serviceUuid, UUID characteristicUuid, UUID descriptorUuid, byte[] value) {
        BluetoothGattCharacteristic c = find(serviceUuid, characteristicUuid);
        BluetoothGattDescriptor d = c == null ? null : c.getDescriptor(descriptorUuid);
        if (d == null || gatt == null) {
            fail("descriptor_not_found");
            return false;
        }
        try {
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = gatt.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS;
            } else {
                ok = d.setValue(value) && gatt.writeDescriptor(d);
            }
            if (!ok) fail("descriptor_write_start_failed");
            return ok;
        } catch (RuntimeException e) {
            fail("permission");
            return false;
        }
    }

    private BluetoothGattCharacteristic find(UUID serviceUuid, UUID characteristicUuid) {
        if (gatt == null || serviceUuid == null || characteristicUuid == null) return null;
        BluetoothGattService s = gatt.getService(serviceUuid);
        return s == null ? null : s.getCharacteristic(characteristicUuid);
    }

    void disconnect() {
        closed = true;
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try { g.disconnect(); } catch (RuntimeException ignored) { }
            try { g.close(); } catch (RuntimeException ignored) { }
        }
        BluetoothHostBridge.state.gattDisconnected();
    }

    static void disconnectCurrent() {
        BluetoothGattClient c = current;
        current = null;
        if (c != null) c.disconnect();
    }

    /** Public for the caller to inspect/close; also convenient in tests. */
    String address() { return address; }
}