package dev.idroid.panel;

/** MOCK: R117.1.2.4 failed user request preserves id and permits at most one retry. */
public final class WifiUserRetryBudgetTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision first =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 0L);
        check(first.decision == WifiScanResultGate.DECISION_START, "first starts");
        check(gate.onPlatformStartResult(first.request.id, true, 1L), "first accepted");
        check(gate.acceptBroadcast(1_000L, false, false, -1L, gate.beginRead())
                == WifiScanResultGate.RESULT_SYSTEM_THROTTLED, "first throttled");
        long firstId = first.request.id;
        check(first.request.completionStatus == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "original failure preserved");

        WifiScanResultGate.RequestDecision retry =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 11_000L);
        check(retry.decision == WifiScanResultGate.DECISION_START, "one retry allowed");
        check(retry.request.retryAttempt == 1, "retryAttempt=1");
        check(retry.request.retryOfId == firstId, "retry references original request");
        check(first.request.completionStatus == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "original request status is not overwritten");
        check(gate.onPlatformStartResult(retry.request.id, true, 11_001L), "retry accepted");
        check(gate.acceptBroadcast(12_000L, false, false, -1L, gate.beginRead())
                == WifiScanResultGate.RESULT_SYSTEM_THROTTLED, "retry throttled");

        WifiScanResultGate.RequestDecision exhausted =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 23_000L);
        check(exhausted.decision == WifiScanResultGate.DECISION_RETRY_EXHAUSTED,
                "second retry refused");
        check(exhausted.request.completionStatus
                        == WifiScanResultGate.RESULT_RETRY_EXHAUSTED,
                "exhausted completion");
        check(exhausted.request.retryAttempt == 2, "attempt count recorded");
        check(gate.dispatchCountInWindow(23_000L) == 2,
                "retry-exhausted tap does not call startScan");

        // The retry chain is not permanent: after the retry window a later explicit user
        // action is treated as a fresh request, not an infinite retry loop.
        WifiScanResultGate.RequestDecision freshCycle =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 140_000L);
        check(freshCycle.decision == WifiScanResultGate.DECISION_START,
                "new request after retry window");
        check(freshCycle.request.retryAttempt == 0, "reset retry attempt");

        System.out.println("WifiUserRetryBudgetTest: ok (MOCK)");
    }
}