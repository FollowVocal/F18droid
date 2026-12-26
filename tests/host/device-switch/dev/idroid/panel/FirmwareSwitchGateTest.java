// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class FirmwareSwitchGateTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        FirmwareSwitchGate gate = new FirmwareSwitchGate();
        long pending = gate.reserveFirmware();
        check(pending != 0 && gate.firmwareBusy() && !gate.beginSwitch(), "pending download excludes switch");
        check(gate.beginFirmware(pending) && !gate.beginFirmware(pending), "single service delivery");
        check(!gate.beginSwitch() && gate.reserveFirmware() == 0, "download/install excludes switch and duplicate");
        gate.finishFirmware(pending);
        check(gate.beginSwitch() && gate.reserveFirmware() == 0, "switch excludes firmware start");
        gate.endSwitch();
        long next = gate.reserveFirmware();
        gate.finishFirmware(pending);
        check(!gate.beginFirmware(pending) && gate.beginFirmware(next), "stale ticket cannot begin or clear next job");
        gate.finishFirmware(next);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 500; ++i) {
                CountDownLatch start = new CountDownLatch(1);
                Future<Long> firmware = pool.submit(() -> { start.await(); return gate.reserveFirmware(); });
                Future<Boolean> change = pool.submit(() -> { start.await(); return gate.beginSwitch(); });
                start.countDown();
                long ticket = firmware.get();
                boolean switching = change.get();
                check((ticket != 0) != switching, "download and switch claims are mutually exclusive");
                if (switching) gate.endSwitch(); else gate.finishFirmware(ticket);
            }
        } finally {
            pool.shutdownNow();
        }
        check(DisplaySocketName.forApp("org.f18droid.panel.preview", 10015).length() < 104, "portable name");
        check(!DisplaySocketName.forApp("org.f18droid.panel.preview", 10015)
                .equals(DisplaySocketName.forApp("org.f18droid.panel.r118c", 10015)), "package separation");
        check(!DisplaySocketName.forApp("org.f18droid.panel.preview", 10015)
                .equals(DisplaySocketName.forApp("org.f18droid.panel.preview", 110015)), "Android user separation");
        System.out.println("FirmwareSwitchGateTest: PASS (500 concurrent claims)");
    }
}
