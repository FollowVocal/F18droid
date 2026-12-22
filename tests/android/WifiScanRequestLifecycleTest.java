package dev.idroid.panel;

/** MOCK: R117.1.2.4 Activity hide/shutdown never leaves permanent lock or reservation. */
public final class WifiScanRequestLifecycleTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 0L);
        check(user.decision == WifiScanResultGate.DECISION_START, "user starts");
        check(gate.foregroundGuardUntilMs() == 30_000L, "guard armed while visible");
        check(gate.onPlatformStartResult(user.request.id, true, 1L), "accepted");
        check(gate.awaitingFresh(), "active task present");

        // ConnectivityActivity.onStop: release the foreground reservation but do not
        // invent a completion for the in-flight Android call.
        gate.setForegroundVisible(false);
        check(gate.foregroundGuardUntilMs() == Long.MIN_VALUE, "guard released on hide");
        check(gate.awaitingFresh(), "in-flight task is not silently cancelled by hide");

        check(gate.shutdown(2_000L) == 1, "shutdown advances generation");
        check(!gate.awaitingFresh(), "shutdown clears active task");
        check(gate.foregroundGuardUntilMs() == Long.MIN_VALUE, "shutdown clears guard");
        check(gate.dispatchCountInWindow(2_000L) == 0, "shutdown clears budget history");
        check(gate.freshAgeMs(2_000L) == -1L, "shutdown clears fresh state");
        check(gate.lastFreshRequestId() == -1L, "shutdown clears fresh attribution");

        // A late broadcast from the old session/read generation is rejected.
        int detachedGen = gate.currentGeneration();
        int late = gate.acceptBroadcast(3_000L, true, true, 999L, detachedGen - 1);
        check(late == WifiScanResultGate.RESULT_STALE_IGNORED,
                "late result after shutdown is ignored");

        // A restarted / recreated gate has no stale lock or quota reservation.
        WifiScanResultGate restarted = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision afterRestart =
                restarted.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 0L);
        check(afterRestart.decision == WifiScanResultGate.DECISION_START,
                "restart starts fresh user scan");
        check(restarted.dispatchCountInWindow(0L) == 1, "restart budget starts at zero+one");

        // Permission revocation likewise releases guard, cooldown and local budget.
        restarted.invalidateForPermission(1_000L);
        check(restarted.foregroundGuardUntilMs() == Long.MIN_VALUE,
                "permission invalidation clears guard");
        WifiScanResultGate.RequestDecision afterGrant =
                restarted.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(afterGrant.decision == WifiScanResultGate.DECISION_START,
                "future grant allows immediate explicit user tap");

        System.out.println("WifiScanRequestLifecycleTest: ok (MOCK)");
    }
}