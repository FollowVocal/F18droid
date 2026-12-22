// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline guest background scan test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiGuestBackgroundScanTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // Guest fresh-reuse disabled and guest min interval 10s to observe both rules.
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 0L, 0L, 10_000L);

        WifiScanResultGate.RequestDecision first = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(first.decision == WifiScanResultGate.DECISION_START, "guest initial dispatch");
        check(gate.onPlatformStartResult(first.request.id, true, 0L), "initial accepted");
        int read = gate.beginRead();
        check(gate.acceptBroadcast(100L, true, false, -1L, read)
                == WifiScanResultGate.RESULT_EMPTY_FRESH, "empty fresh completes request");
        check(!gate.hasFreshResults(), "empty table is not cache-reusable");

        // Within guest min interval: defer instead of a duplicate Android scan.
        WifiScanResultGate.RequestDecision deferred = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 5_000L);
        check(deferred.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "guest deferred inside guest min interval");
        check(deferred.request.completionStatus == WifiScanResultGate.RESULT_DEFERRED,
                "deferred recorded");
        WifiScanResultGate.RequestDecision deferredEdge = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 9_999L);
        check(deferredEdge.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "guest still deferred before 10s");

        // At 10s boundary guest dispatches; real scan result arrives.
        WifiScanResultGate.RequestDecision second = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 10_000L);
        check(second.decision == WifiScanResultGate.DECISION_START,
                "guest dispatches at guest cooldown boundary");
        check(gate.onPlatformStartResult(second.request.id, true, 10_000L), "second accepted");
        read = gate.beginRead();
        check(gate.acceptBroadcast(10_100L, true, true, 1_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "guest fresh result");
        check(gate.lastResultTimestampMs() == 1_000L, "timestamp recorded");

        // Fresh-reuse window is 0 here, so guest is deferred by its own min interval.
        WifiScanResultGate.RequestDecision d2 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 10_200L);
        check(d2.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "guest min interval only belongs to guest");

        // User foreground is NOT affected by guest's min interval or deferral.
        WifiScanResultGate.RequestDecision user = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 10_300L);
        check(user.decision == WifiScanResultGate.DECISION_START,
                "user foreground starts while guest is deferred");
        check(gate.onPlatformStartResult(user.request.id, true, 10_300L), "user accepted");
        read = gate.beginRead();
        check(gate.acceptBroadcast(10_400L, true, true, 2_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "user fresh result");

        // User dispatch must not move the guest's own cooldown boundary.
        WifiScanResultGate.RequestDecision d3 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 19_900L);
        check(d3.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "user dispatch does not reset guest cooldown");
        WifiScanResultGate.RequestDecision d4 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 20_000L);
        check(d4.decision == WifiScanResultGate.DECISION_START,
                "guest resumes at boundary measured from its own dispatch");

        System.out.println("WifiGuestBackgroundScanTest: ok (MOCK)");
    }
}
