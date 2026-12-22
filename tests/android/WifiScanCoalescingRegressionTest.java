package dev.idroid.panel;

/** MOCK: R117.1.2.4 one Android task; multiple waiters coalesce and share a result. */
public final class WifiScanCoalescingRegressionTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision guest =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(guest.decision == WifiScanResultGate.DECISION_START, "guest starts");
        check(gate.onPlatformStartResult(guest.request.id, true, 1L), "guest accepted");

        WifiScanResultGate.RequestDecision user1 =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 500L);
        check(user1.decision == WifiScanResultGate.DECISION_COALESCE, "user coalesces on active");
        check(user1.request.coalesced, "user flagged coalesced");
        WifiScanResultGate.RequestDecision guest2 =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 1_000L);
        check(guest2.decision == WifiScanResultGate.DECISION_COALESCE,
                "background coalesces instead of second task");
        check(gate.dispatchCountInWindow(1_000L) == 1,
                "exactly one Android task dispatched");

        int fresh = gate.acceptBroadcast(2_000L, true, true, 1_500L, gate.beginRead());
        check(fresh == WifiScanResultGate.RESULT_FRESH, "single fresh result");
        check(guest.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "guest waiter completed");
        check(user1.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "user waiter completed");
        check(guest2.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "second guest waiter completed");
        check(guest.request.resultGeneration == 1
                && user1.request.resultGeneration == 1
                && guest2.request.resultGeneration == 1, "all share generation 1");
        check(gate.currentGeneration() == 1, "one generation for one scan");

        // A new guest poll inside the fresh window reuses cache rather than starting.
        WifiScanResultGate.RequestDecision reuse =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 3_000L);
        check(reuse.decision == WifiScanResultGate.DECISION_REUSE_CACHE,
                "fresh cache reuse after coalesced result");
        check(reuse.request.cachedAtMs == 2_000L, "cachedAt points to fresh result");
        check(gate.dispatchCountInWindow(3_000L) == 1, "no duplicate scan storm");

        System.out.println("WifiScanCoalescingRegressionTest: ok (MOCK)");
    }
}