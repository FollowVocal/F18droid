package dev.idroid.panel;

/** MOCK: R117.1.2.4 application-level foreground quota and 2-slot reservation. */
public final class WifiForegroundQuotaReservationTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        long[] times = {0L, 11_000L, 22_000L, 33_000L};
        for (int i = 0; i < times.length; i++) {
            WifiScanResultGate.RequestDecision d =
                    gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, times[i]);
            check(d.decision == WifiScanResultGate.DECISION_START,
                    "user scan " + i + " should start");
            check(gate.onPlatformStartResult(d.request.id, true, times[i] + 1L),
                    "accepted " + i);
            check(gate.acceptBroadcast(times[i] + 1_000L, true, false, -1L,
                    gate.beginRead()) == WifiScanResultGate.RESULT_EMPTY_FRESH,
                    "empty fresh " + i);
        }
        check(gate.dispatchCountInWindow(33_000L) == 4, "four app dispatches in 120s");

        WifiScanResultGate.RequestDecision fifth =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 44_000L);
        check(fifth.decision == WifiScanResultGate.DECISION_LOCAL_BUDGET_DEFERRED,
                "fifth foreground request waits for local budget");
        check("foreground_window_budget".equals(fifth.reason), "budget reason");
        check(fifth.request.completionStatus
                        == WifiScanResultGate.RESULT_LOCAL_BUDGET_DEFERRED,
                "local budget deferred completion");
        check(gate.dispatchCountInWindow(44_000L) == 4, "deferral consumes no dispatch");

        // Once the oldest dispatch leaves the 120s window, the reserved user slot returns.
        WifiScanResultGate.RequestDecision later =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 130_000L);
        check(later.decision == WifiScanResultGate.DECISION_START,
                "budget window rolls forward");
        check(later.request.baselineTimestampMs == -1L,
                "no fake fresh baseline after empty results");

        System.out.println("WifiForegroundQuotaReservationTest: ok (MOCK)");
    }
}