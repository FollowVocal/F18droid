// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.util.function.BooleanSupplier;

/** Stops the old guest and waits for positive exit evidence before saving a new target. */
final class DeviceSwitchFlow {
    static final long POLL_MS = 50;

    interface Backend {
        PanelProbeResult probe(int port, BooleanSupplier cancelled);
        void stopOldGuest();
        boolean oldGuestExited();
        long uptimeMillis();
        void sleep(long millis);
        void select(Device target);
        boolean currentIs(Device target);
    }

    private DeviceSwitchFlow() { }

    static boolean run(int port, Device target, BooleanSupplier cancelled,
                       long guestExitMs, Backend backend) {
        if (target == null || backend == null) throw new IllegalArgumentException("missing switch target or backend");
        if (isCancelled(cancelled)) return false;

        // The panel probe is diagnostic; it cannot prove which process owns the port.
        PanelProbeResult probe = backend.probe(port, cancelled);
        if (probe == PanelProbeResult.CANCELLED || isCancelled(cancelled)) return false;

        backend.stopOldGuest();
        long began = backend.uptimeMillis();
        while (!backend.oldGuestExited()) {
            if (backend.uptimeMillis() - began >= Math.max(0, guestExitMs)) return false;
            backend.sleep(POLL_MS);
        }
        backend.select(target);
        return backend.currentIs(target);
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return cancelled != null && cancelled.getAsBoolean();
    }
}
