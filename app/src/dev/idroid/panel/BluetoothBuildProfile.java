// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * R117.1.3.3 Host-side build profile gate (design from R117.1.3.2C).
 *
 * Only the exact tuple iPhone14,7 + 24B156 + Darwin 24.5.0 is approved for the
 * upstream Host Bluetooth implementation. The F18droid 22G100 target is valid
 * but fail-closed: BluetoothLink.open() returns null, no discovery.sock is
 * bound and no scan/pairing/GATT path is started. Unknown tuples are invalid
 * and fail closed too.
 *
 * The kernel has its own independent iPhone14,7 / 24B156 H4 gate. This class
 * never overrides Guest identity, Kernel arguments or the UI.
 */
final class BluetoothBuildProfile {
    enum BuildId { UNKNOWN, BUILD_24B156, BUILD_22G100 }

    static final String MACHINE = "iPhone14,7";
    static final String BUILD_24B156 = "24B156";
    static final String BUILD_22G100 = "22G100";
    static final String DARWIN_24B156 = "24.5.0";
    static final String DARWIN_22G100 = "24.6.0";

    final String machine, build, darwin;
    final BuildId id;
    final boolean valid;
    final boolean approvedForH4;
    final boolean vendorPending;

    private BluetoothBuildProfile(String machine, String build, String darwin, BuildId id,
                                  boolean valid, boolean approvedForH4, boolean vendorPending) {
        this.machine = machine;
        this.build = build;
        this.darwin = darwin;
        this.id = id;
        this.valid = valid;
        this.approvedForH4 = approvedForH4;
        this.vendorPending = vendorPending;
    }

    private static BluetoothBuildProfile unknown(String machine, String build, String darwin) {
        return new BluetoothBuildProfile(machine, build, darwin, BuildId.UNKNOWN,
                false, false, false);
    }

    /** Exact, joint machine + OS build + Darwin selection; never machine alone. */
    static BluetoothBuildProfile select(String machine, String build, String darwin) {
        if (!MACHINE.equals(machine)) return unknown(machine, build, darwin);
        if (BUILD_24B156.equals(build) && DARWIN_24B156.equals(darwin))
            return new BluetoothBuildProfile(machine, build, darwin, BuildId.BUILD_24B156,
                    true, true, false);
        if (BUILD_22G100.equals(build) && DARWIN_22G100.equals(darwin))
            return new BluetoothBuildProfile(machine, build, darwin, BuildId.BUILD_22G100,
                    true, false, true);
        return unknown(machine, build, darwin);
    }

    /** Device.model on this F18 branch carries the profile suffix; normalize only that suffix. */
    static String machineOf(Device device) {
        if (device == null) return null;
        String model = device.model;
        if (model != null && model.startsWith(MACHINE)) return MACHINE;
        return model;
    }

    static BluetoothBuildProfile forDevice(Device device) {
        if (device == null) return unknown(null, null, null);
        return select(machineOf(device), device.build, device.darwin);
    }

    static BluetoothBuildProfile current(android.content.Context context) {
        return forDevice(Device.current(context));
    }

    /** Host Bluetooth is enabled only for the approved 24B156 tuple (tested pure table). */
    static boolean hostAllowed(String machine, String build, String darwin) {
        return BluetoothBuildProfileRules.hostAllowed(machine, build, darwin);
    }

    static boolean hostAllowed(android.content.Context context) {
        return hostAllowed(machineOf(Device.current(context)), Device.current(context).build,
                Device.current(context).darwin);
    }

    static boolean is22G100(android.content.Context context) {
        BluetoothBuildProfile p = current(context);
        return p.valid && p.id == BuildId.BUILD_22G100;
    }

    /** Pure host-open decision for MOCK tests; mirrors BluetoothLink.open() gates. */
    static boolean openAllowed(android.content.Context context, boolean supported,
                               boolean focused, boolean permitted) {
        return supported && focused && permitted && hostAllowed(context);
    }
}