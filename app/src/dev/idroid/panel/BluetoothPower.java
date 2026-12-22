// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * Upstream BluetoothPower lifecycle ported onto R117.1.3.1 safety state.
 *
 * iOS owns its Bluetooth switch. Android only authorizes access to its real radio and may
 * ask the user through ACTION_REQUEST_ENABLE; it never disables Android Bluetooth. When the
 * Guest must be turned off, only the Guest BluetoothManager is signalled through the
 * installer 'B' quick action, and only for an approved Host build (never 22G100).
 */
final class BluetoothPower {
    static final int PERMISSION = 72, ENABLE = 73;

    private final Activity activity;
    private final BluetoothPowerState state = new BluetoothPowerState();
    final BluetoothPairing pairing;
    private BluetoothLink link;
    private int boundGeneration = -1;
    private boolean registered;
    private boolean hadPermission;
    private boolean revokedBlock;

    BluetoothPower(Activity activity) {
        this.activity = activity;
        pairing = new BluetoothPairing(activity);
    }

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            // Read the real adapter state. Never take a power command from a broadcast.
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) reconcile();
        }
    };

    void focus(boolean foreground) {
        pairing.focus(foreground);
        // A Guest restart invalidates the old endpoint and its pending permission/enable.
        if (link != null && boundGeneration != Kernel.generation()) closeLink();
        boolean permitted = BluetoothLink.permitted(activity);
        boolean revoked = hadPermission && !permitted;
        if (revoked) {
            revokedBlock = true;
            permissionRevoked();
        } else if (permitted) {
            revokedBlock = false;
        }
        hadPermission = permitted;
        state.focus(foreground);
        if (foreground && state.pending() == BluetoothPowerState.WAIT_FOCUS) authorized();
        // A revoked grant stops the Host service until the user grants it again.
        if (revokedBlock) return;
        // A system prompt obscures the panel. No radio work is allowed until we have
        // both a grant and focus. onPause/onStop always disconnects.
        if (state.pending() != BluetoothPowerState.NONE) return;
        if (foreground && link == null) {
            link = BluetoothLink.open(activity, this::powerOn, this::reconcile, pairing);
            if (link == null) return;
            boundGeneration = Kernel.generation();
            state.linkOpened();
            IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            // The Bluetooth service can run outside the system UID.
            if (Build.VERSION.SDK_INT >= 33)
                activity.registerReceiver(stateReceiver, filter, Context.RECEIVER_EXPORTED);
            else activity.registerReceiver(stateReceiver, filter);
            registered = true;
            reconcile();
        } else if (!foreground) {
            closeLink();
        } else if (link != null) {
            reconcile();
        }
    }

    void stop() {
        state.focus(false);
        state.setPending(BluetoothPowerState.NONE);
        pairing.stopCarInquiry();
        pairing.audio().clear();
        pairing.stop();
        closeLink();
    }

    private void closeLink() {
        if (link == null) return;
        if (registered) {
            try { activity.unregisterReceiver(stateReceiver); }
            catch (RuntimeException ignored) { }
            registered = false;
        }
        link.close();
        link = null;
        state.linkClosed();
    }

    void input() {
        if (link == null) return;
        // Guest restart: do not send input to the retired endpoint.
        if (boundGeneration != Kernel.generation()) {
            closeLink();
            return;
        }
        link.input();
        pairing.audio().input(SystemClock.elapsedRealtime());
    }

    // When the guest boots or regains focus, the radio may no longer be available.
    // Never enable iOS Bluetooth just because Android did.
    void reconcile() {
        if (link == null || state.pending() != BluetoothPowerState.NONE) return;
        // Keep the private listener open so a Guest P notice can still ask for access,
        // matching upstream. Revocation of an earlier grant closes the service below.
        if (!BluetoothLink.permitted(activity)) {
            off();
            return;
        }
        if (!HomeReady.isSince(activity, 0)) return;
        if (!BluetoothLink.adapterOn(activity)) off();
    }

    /** Called when the Nearby devices grant is revoked while the Host link is running. */
    void permissionChanged() {
        boolean permitted = BluetoothLink.permitted(activity);
        if (hadPermission && !permitted) {
            revokedBlock = true;
            permissionRevoked();
        } else {
            if (permitted) revokedBlock = false;
            reconcile();
        }
        hadPermission = permitted;
    }

    private void permissionRevoked() {
        pairing.stopCarInquiry();
        pairing.audio().clear();
        pairing.stop();
        closeLink();
        off();
    }

    private void off() {
        if (link != null) link.accessResult(false);
        state.noteGuestOff();
        // Guest BluetoothManager only; Android's own radio is never disabled here.
        // 22G100 is Host-gated: never send the installer 'B' action on that build.
        if (BluetoothBuildProfile.hostAllowed(activity))
            Installer.quickAction(activity, (byte)'B');
    }

    private void authorized() {
        state.setPending(state.waitFocusState());
        if (state.canAccess() && link != null) link.accessResult(true);
    }

    // Called only for a new guest controller following foreground input.
    private void powerOn() {
        if (state.pending() != BluetoothPowerState.NONE) return;
        if (activity.isFinishing() || activity.isDestroyed()) {
            stop();
            return;
        }
        state.beginPowerOn(Kernel.generation());
        try {
            if (!BluetoothLink.permitted(activity)) {
                state.setPending(BluetoothPowerState.PERMISSION);
                activity.requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,
                        Manifest.permission.BLUETOOTH_CONNECT}, PERMISSION);
                return;
            }
            BluetoothAdapter adapter = BluetoothLink.adapter(activity);
            if (adapter != null && adapter.getState() == BluetoothAdapter.STATE_OFF) {
                // Only Android's own confirmation may turn on the phone's radio.
                state.setPending(BluetoothPowerState.ENABLE);
                activity.startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), ENABLE);
                return;
            }
            if (adapter != null && adapter.isEnabled() && BluetoothLink.adapterOn(activity)) {
                authorized();
                return;
            }
        } catch (RuntimeException unavailable) {
            state.setPending(BluetoothPowerState.NONE);
        }
        off();
    }

    private boolean finish(int request) {
        if (state.pending() != request) return false;
        boolean live = state.finish(request, Kernel.generation(),
                BluetoothBuildProfile.hostAllowed(activity),
                activity.isFinishing(), activity.isDestroyed());
        if (!live && link != null) link.accessResult(false);
        return live;
    }

    void permissionResult(boolean answered) {
        if (!finish(PERMISSION)) return;
        if (BluetoothLink.permitted(activity)) {
            powerOn();
            return;
        }
        off();
        if (answered && !activity.shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_SCAN)
                && !activity.shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) {
            Dialogs.builder(activity).setMessage(R.string.bluetooth_permission_off)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.settings_title, (dialog, which) -> {
                        Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", activity.getPackageName(), null));
                        if (settings.resolveActivity(activity.getPackageManager()) != null)
                            activity.startActivity(settings);
                    }).show();
        }
    }

    void enableResult(boolean accepted) {
        if (!finish(ENABLE)) return;
        if (!accepted || !BluetoothLink.adapterOn(activity)) off();
        else authorized();
    }
}