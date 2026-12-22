// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * R117.1.3.1 MOCK-testable state for BluetoothPower.
 *
 * Android owns the real radio; iOS owns its Bluetooth switch. These transitions let the
 * Host ask for permission/enable confirmation and turn the Guest off without ever issuing
 * an Android disable request.
 */
final class BluetoothPowerState {
    static final int NONE = 0;
    static final int PERMISSION = 1;
    static final int ENABLE = 2;
    static final int WAIT_FOCUS = 3;

    static final int STEP_PERMISSION = 1;
    static final int STEP_ENABLE = 2;
    static final int STEP_AUTHORIZED = 3;
    static final int STEP_OFF = 4;

    private boolean focused;
    private boolean linkOpen;
    private int pending;
    private int boot;
    private int guestOffCount;
    private boolean androidDisableRequested;

    /** Both runtime permissions are required before touching BluetoothAdapter. */
    static boolean permissionGranted(boolean supported, boolean scan, boolean connect) {
        return supported && scan && connect;
    }

    /** What the next step of a foreground power notice must do. */
    static int powerStep(boolean permitted, boolean adapterPresent, boolean poweredOff,
                         boolean adapterOn) {
        if (!permitted) return STEP_PERMISSION;
        if (adapterPresent && poweredOff) return STEP_ENABLE;
        if (adapterOn) return STEP_AUTHORIZED;
        return STEP_OFF;
    }

    synchronized void focus(boolean foreground) {
        focused = foreground;
    }

    synchronized boolean focused() {
        return focused;
    }

    synchronized boolean linkOpen() {
        return linkOpen;
    }

    synchronized void linkOpened() {
        linkOpen = true;
    }

    synchronized void linkClosed() {
        linkOpen = false;
    }

    synchronized boolean canOpenLink() {
        return focused && pending == NONE && !linkOpen;
    }

    synchronized int pending() {
        return pending;
    }

    synchronized void setPending(int value) {
        pending = value;
    }

    synchronized int beginPowerOn(int generation) {
        boot = generation;
        return boot;
    }

    synchronized int waitFocusState() {
        return focused ? NONE : WAIT_FOCUS;
    }

    synchronized boolean canAccess() {
        return focused && linkOpen && pending == NONE;
    }

    /**
     * A permission/enable result belongs to the current boot and a live phone activity.
     * On mismatch the pending state is cleared and the caller denies radio access.
     */
    synchronized boolean finish(int request, int currentGeneration, boolean phone,
                                boolean finishing, boolean destroyed) {
        if (pending != request) return false;
        pending = NONE;
        return currentGeneration == boot && phone && !finishing && !destroyed;
    }

    synchronized void noteGuestOff() {
        guestOffCount++;
    }

    synchronized int guestOffCount() {
        return guestOffCount;
    }

    /** Invariant: this Host never calls BluetoothAdapter.disable() or an equivalent. */
    synchronized boolean androidDisableRequested() {
        return androidDisableRequested;
    }
}