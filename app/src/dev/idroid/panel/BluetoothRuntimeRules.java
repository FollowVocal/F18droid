// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** Pure R117.1.3.3 gate for upstream J (Wireless iAP / CarPlay) without Android types. */
final class BluetoothRuntimeRules {
    private BluetoothRuntimeRules() { }

    /** F18droid production kernel is read-only and does not expose the upstream flag. */
    static final boolean KERNEL_WIRELESS_IAP = false;

    static boolean iAPBluetooth(boolean started, boolean ended) {
        return KERNEL_WIRELESS_IAP && started && !ended;
    }

    static boolean iAPListenerAllowed(boolean buildAllowed, boolean classicActive,
                                      boolean focused, boolean permitted) {
        return KERNEL_WIRELESS_IAP && buildAllowed && classicActive && focused && permitted;
    }
}
