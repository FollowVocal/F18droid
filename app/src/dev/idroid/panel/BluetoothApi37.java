// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.os.Build;

import java.lang.reflect.Method;

/**
 * Compile-time compatible access to Android API 37 Bluetooth additions.
 *
 * F18droid's formal build uses android-36/android.jar while the independent
 * compatibility check also compiles against android-37.0. EncryptionStatus,
 * getBondStatus(int), getEncryptionStatus(int), isConnected(int) and
 * EXTRA_DISCOVERY_RESULT_TYPE are absent from android-36, so callers use
 * reflection only after the runtime API guard. No hidden API is used.
 */
final class BluetoothApi37 {
    private static final String EXTRA_DISCOVERY_RESULT_TYPE =
            "android.bluetooth.device.extra.DISCOVERY_RESULT_TYPE";

    private BluetoothApi37() { }

    static int discoveryResultType(Intent intent) {
        if (Build.VERSION.SDK_INT < 37 || intent == null) return BluetoothDevice.DEVICE_TYPE_UNKNOWN;
        return intent.getIntExtra(EXTRA_DISCOVERY_RESULT_TYPE, BluetoothDevice.DEVICE_TYPE_UNKNOWN);
    }

    static boolean createBond(BluetoothDevice device, int transport) {
        if (device == null) return false;
        try {
            Method m = BluetoothDevice.class.getMethod("createBond", int.class);
            Object value = m.invoke(device, transport);
            return Boolean.TRUE.equals(value);
        } catch (NoSuchMethodException e) {
            try { return device.createBond(); } catch (RuntimeException unavailable) { return false; }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    static boolean isConnected(BluetoothDevice device, int transport) {
        if (device == null || Build.VERSION.SDK_INT < 37) return false;
        try {
            Method m = BluetoothDevice.class.getMethod("isConnected", int.class);
            Object value = m.invoke(device, transport);
            return Boolean.TRUE.equals(value);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return true;  // fail closed: treat unknown state as occupied
        }
    }

    static boolean hasBredrBond(BluetoothDevice device) {
        if (device == null || Build.VERSION.SDK_INT < 37) return false;
        try {
            Method m = BluetoothDevice.class.getMethod("getBondStatus", int.class);
            return m.invoke(device, BluetoothDevice.TRANSPORT_BREDR) != null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Returns -1 when unavailable/invalid, otherwise the negotiated key size. */
    static int encryptionKeySize(BluetoothDevice device) {
        if (device == null || Build.VERSION.SDK_INT < 37) return -1;
        try {
            Method status = BluetoothDevice.class.getMethod("getEncryptionStatus", int.class);
            Object value = status.invoke(device, BluetoothDevice.TRANSPORT_BREDR);
            if (value == null) return -1;
            Method algorithm = value.getClass().getMethod("getAlgorithm");
            int alg = ((Number) algorithm.invoke(value)).intValue();
            // BluetoothDevice.ENCRYPTION_ALGORITHM_NONE (0) and UNKNOWN (3).
            if (alg == 0 || alg == 3) return -1;
            Method keySize = value.getClass().getMethod("getKeySize");
            return ((Number) keySize.invoke(value)).intValue();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }
}