// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline scan throttling test; no Android runtime or hardware.
package dev.idroid.panel;

public final class WifiScanThrottlingTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L);
        check(!gate.withinThrottle(0L), "no request yet is not throttled");
        check(gate.beginRequest(1000L), "first request accepted");
        check(gate.withinThrottle(1000L), "immediate repeat throttled");
        check(gate.withinThrottle(5999L), "within interval throttled");
        check(!gate.beginRequest(5000L), "repeat at 4s rejected");
        check(gate.awaitingFresh(), "rejected repeat keeps original wait");
        check(!gate.beginRequest(10_999L), "repeat at 9.999s rejected");
        check(gate.withinThrottle(10_999L), "still inside interval before boundary");
        check(!gate.withinThrottle(11_000L), "boundary is exactly 10s");
        check(gate.beginRequest(11_000L), "request at boundary accepted");
        check(!gate.beginRequest(11_001L), "follow-up after boundary throttled again");

        // Platform failure/cancel does not bypass the local cooldown.
        gate.cancelRequest();
        check(!gate.beginRequest(12_000L), "cancel keeps cooldown");
        check(gate.beginRequest(21_000L), "cooldown expires after cancel too");

        // Zero interval disables local throttle but still tracks the wait flag.
        WifiScanResultGate off = new WifiScanResultGate(0L);
        check(off.beginRequest(5_000L), "zero interval first accepted");
        check(off.beginRequest(5_000L), "zero interval repeat accepted");
        check(off.awaitingFresh(), "zero interval waits for broadcast");

        // Negative interval clamps to zero instead of accepting weird cooldown math.
        WifiScanResultGate neg = new WifiScanResultGate(-5L);
        check(neg.beginRequest(0L) && neg.beginRequest(0L), "negative interval clamped to zero");

        // Throttled request must not refresh the cooldown timestamp.
        WifiScanResultGate g2 = new WifiScanResultGate(10_000L);
        check(g2.beginRequest(20_000L), "g2 first accepted");
        check(!g2.beginRequest(25_000L), "g2 repeat rejected");
        check(g2.beginRequest(30_000L), "g2 accepted at original boundary, not shifted");

        System.out.println("WifiScanThrottlingTest: ok (MOCK)");
    }
}