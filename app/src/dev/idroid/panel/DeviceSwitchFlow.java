// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.util.function.BooleanSupplier;

/**
 * Pure-Java device switch gate used by Kernel.switchTo() (R118-C-FIX-03).
 *
 * <p>Order matters: the panel is probed before the old guest is stopped. Only a healthy
 * {@link PanelProbeResult#RESPONDED} or a clean {@link PanelProbeResult#PEER_DISCONNECTED}
 * allows the subsequent stop / wait / persist steps; every other result throws
 * {@link PanelProbeException} and touches nothing. Cancellation before the commit returns
 * false without selecting the target. Once the old guest is stopped the switch is committed,
 * so a later cancellation only ends the panel-gone wait and still persists the target.
 */
final class DeviceSwitchFlow {
    static final long POLL_MS = 50;

    interface Backend {
        PanelProbeResult probe(int port, BooleanSupplier cancelled);
        void stopOldGuest();
        boolean panelStillServing();
        long uptimeMillis();
        void sleep(long millis);
        void select(Device target);
        boolean currentIs(Device target);
    }

    private DeviceSwitchFlow() { }

    static boolean run(int port, Device target, BooleanSupplier cancelled,
                       long panelGoneMs, Backend backend) throws PanelProbeException {
        if (target == null) throw new IllegalArgumentException("missing switch target");
        if (backend == null) throw new IllegalArgumentException("missing switch backend");
        if (isCancelled(cancelled)) return false;

        PanelProbeResult probe = backend.probe(port, cancelled);
        if (probe == null) probe = PanelProbeResult.IO_ERROR;
        if (probe == PanelProbeResult.CANCELLED || isCancelled(cancelled)) {
            return false;
        }
        if (!probe.allowsDeviceSwitch()) {
            throw new PanelProbeException(probe);
        }
        // The caller may cancel while the probe was completing; it is still pre-commit.
        if (isCancelled(cancelled)) return false;

        backend.stopOldGuest();
        long deadline = backend.uptimeMillis() + Math.max(0, panelGoneMs);
        while (backend.panelStillServing() && backend.uptimeMillis() < deadline) {
            if (isCancelled(cancelled)) break;  // committed: persist now
            backend.sleep(POLL_MS);
        }
        backend.select(target);
        return backend.currentIs(target);
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return cancelled != null && cancelled.getAsBoolean();
    }
}