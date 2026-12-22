package dev.idroid.panel;

/** MOCK: R117.1.2.4 foreground-first priority and background pause. */
public final class WifiForegroundPriorityTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision guest =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(guest.decision == WifiScanResultGate.DECISION_START, "initial guest start");
        check(gate.onPlatformStartResult(guest.request.id, true, 10L), "guest accepted");
        int fresh = gate.acceptBroadcast(1_000L, true, true, 1_000L,
                gate.beginRead());
        check(fresh == WifiScanResultGate.RESULT_FRESH, "guest fresh");

        // Even with a fresh Guest cache, an explicit user refresh is not reused in production.
        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 5_000L);
        check(user.decision == WifiScanResultGate.DECISION_START,
                "user must start instead of reusing guest cache");
        check(user.request.id != guest.request.id, "independent user request id");
        check(user.request.baselineTimestampMs == 1_000L, "user baseline captured");
        check(user.generation == 1, "pre-dispatch generation");
        check(gate.onPlatformStartResult(user.request.id, true, 5_010L), "user accepted");

        // A background request cannot take over while the user task is running.
        WifiScanResultGate.RequestDecision bgDuringUser =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 6_000L);
        check(bgDuringUser.decision == WifiScanResultGate.DECISION_COALESCE,
                "guest coalesces onto active user task");
        check(bgDuringUser.request.coalesced, "coalesced record flagged");
        check(gate.dispatchCountInWindow(6_000L) == 2,
                "only guest + user Android dispatches");

        int userFresh = gate.acceptBroadcast(7_000L, true, true, 2_000L,
                gate.beginRead());
        check(userFresh == WifiScanResultGate.RESULT_FRESH, "user fresh result");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "user completed fresh");
        check(bgDuringUser.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "coalesced guest receives same result");
        check(gate.currentGeneration() == 2, "generation advanced once");

        // Foreground quota remains available after the background task and user cooldown.
        WifiScanResultGate.RequestDecision later =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 18_000L);
        check(later.decision == WifiScanResultGate.DECISION_START,
                "foreground priority user slot remains available");
        check(later.request.id > bgDuringUser.request.id, "new independent user id");

        System.out.println("WifiForegroundPriorityTest: ok (MOCK)");
    }
}