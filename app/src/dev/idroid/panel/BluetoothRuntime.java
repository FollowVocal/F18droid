// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * R117.1.3.3 runtime gate for upstream J (Wireless iAP / CarPlay listener).
 *
 * Upstream only enables J when the Guest kernel booted with the wireless iAP
 * flag. F18droid's production kernel is read-only in this round and does not
 * expose that flag, so the restored listener path stays fail-closed here.
 * Nothing in this class fakes a listener or a Guest success.
 */
final class BluetoothRuntime {
    private BluetoothRuntime() { }

    /** F18droid kernel does not pass the upstream Wireless iAP boot flag. */
    static final boolean KERNEL_WIRELESS_IAP = BluetoothRuntimeRules.KERNEL_WIRELESS_IAP;

    static boolean iAPBluetooth() {
        return BluetoothRuntimeRules.iAPBluetooth(Kernel.started(), Kernel.ended());
    }

    /** Pure gate used by MOCK tests for the J listener decision. */
    static boolean iAPListenerAllowed(boolean buildAllowed, boolean classicActive,
                                      boolean focused, boolean permitted) {
        return BluetoothRuntimeRules.iAPListenerAllowed(buildAllowed, classicActive, focused, permitted);
    }
}
