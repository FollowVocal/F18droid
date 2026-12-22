// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.LocalSocket;
import android.os.Build;

import java.io.IOException;
import java.util.Locale;

/**
 * Upstream output handshake adapter, intentionally fail-closed for the audio
 * transport in R117.1.3.3 (this round forbids starting A2DP/SCO/ISO).
 *
 * keySize() keeps upstream's public-API verification and never invents a key
 * size. When no verified route exists it returns 0, which makes the restored
 * pairing state machine stop rather than report a fake Pairing Complete.
 */
final class BluetoothOutput implements Runnable {
    private final Context context;
    private final BluetoothDevice device;
    private final LocalSocket socket;
    private final BluetoothCarPlay.Session car;
    private volatile boolean stopped;

    BluetoothOutput(Context context, BluetoothDevice device, LocalSocket socket,
                    BluetoothCarPlay.Session car) {
        this.context = context.getApplicationContext();
        this.device = device;
        this.socket = socket;
        this.car = car;
    }

    private static boolean matches(AudioDeviceInfo port, BluetoothDevice device) {
        return port != null && port.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                && device != null && device.getAddress().equalsIgnoreCase(port.getAddress());
    }

    private static AudioDeviceInfo port(Context context) {
        AudioManager manager = context.getSystemService(AudioManager.class);
        if (manager == null) return null;
        AudioDeviceInfo result = null;
        for (AudioDeviceInfo info : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (info.getType() != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) continue;
            if (result != null) return null;
            result = info;
        }
        return result;
    }

    static BluetoothDevice active(Context context, BluetoothAdapter adapter) {
        try {
            AudioDeviceInfo info = port(context);
            if (info == null) return null;
            String address = info.getAddress().toUpperCase(Locale.ROOT);
            if (!BluetoothAdapter.checkBluetoothAddress(address)) return null;
            BluetoothDevice device = adapter.getRemoteDevice(address);
            return keySize(context, device) != 0 ? device : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean matches(Context context, BluetoothDevice device) {
        return device != null && matches(port(context), device);
    }

    // A bond by itself is not an audio connection. Do not connect a profile,
    // change the host's active device, or accept an ambiguous media route.
    static int keySize(Context context, BluetoothDevice device) {
        try {
            BluetoothAdapter adapter = BluetoothLink.adapter(context);
            if (adapter == null || device == null
                    || adapter.getProfileConnectionState(BluetoothProfile.A2DP)
                    != BluetoothProfile.STATE_CONNECTED
                    || !matches(context, device)) return 0;
            if (Build.VERSION.SDK_INT < 37) return 0;  // no public encryption query; fail closed
            if (!BluetoothApi37.hasBredrBond(device)) return 0;
            int bytes = BluetoothApi37.encryptionKeySize(device);
            return bytes >= 7 && bytes <= 16 ? bytes : 0;
        } catch (RuntimeException unavailable) {
            return 0;
        }
    }

    @Override public void run() {
        // A2DP/SCO and the guest A2DP sink are out of scope in this round.
        // Drop the link rather than pretend the audio transport succeeded.
        try { socket.close(); } catch (IOException ignored) { }
        stop();
    }

    synchronized void stop() {
        stopped = true;
        if (car != null) car.close();
    }

    boolean stopped() {
        return stopped;
    }
}