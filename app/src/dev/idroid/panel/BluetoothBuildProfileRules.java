// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** Pure R117.1.3.3 build-profile decision table (no Android framework dependency). */
final class BluetoothBuildProfileRules {
    static final String MACHINE = "iPhone14,7";
    static final String BUILD_24B156 = "24B156";
    static final String BUILD_22G100 = "22G100";
    static final String DARWIN_24B156 = "24.5.0";
    static final String DARWIN_22G100 = "24.6.0";

    enum Build { UNKNOWN, BUILD_24B156, BUILD_22G100 }

    private BluetoothBuildProfileRules() { }

    static Build classify(String machine, String build, String darwin) {
        if (!MACHINE.equals(machine)) return Build.UNKNOWN;
        if (BUILD_24B156.equals(build) && DARWIN_24B156.equals(darwin)) return Build.BUILD_24B156;
        if (BUILD_22G100.equals(build) && DARWIN_22G100.equals(darwin)) return Build.BUILD_22G100;
        return Build.UNKNOWN;
    }

    static boolean valid(String machine, String build, String darwin) {
        return classify(machine, build, darwin) != Build.UNKNOWN;
    }

    /** Only the exact 24B156 tuple may run the upstream Host Bluetooth panel. */
    static boolean hostAllowed(String machine, String build, String darwin) {
        return classify(machine, build, darwin) == Build.BUILD_24B156;
    }

    static boolean approvedForH4(String machine, String build, String darwin) {
        return hostAllowed(machine, build, darwin);
    }

    static boolean failClosed(String machine, String build, String darwin) {
        return !valid(machine, build, darwin);
    }

    /** 22G100: BluetoothLink.open() returns null; no bind, scan, pairing or GATT. */
    static boolean openAllowed(String machine, String build, String darwin,
                               boolean supported, boolean focused, boolean permitted) {
        return supported && focused && permitted && hostAllowed(machine, build, darwin);
    }

    static boolean installerBActionAllowed(String machine, String build, String darwin) {
        return hostAllowed(machine, build, darwin);
    }

    static boolean kernelSocketArgumentAllowed(String machine, String build, String darwin) {
        return hostAllowed(machine, build, darwin);
    }
}