package dev.idroid.panel;

/** MOCK: R117.1.2.4 guest background pause during user priority and resume after guard. */
public final class WifiGuestScanPauseResumeTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 0L);
        check(user.decision == WifiScanResultGate.DECISION_START, "user starts");
        check(gate.onPlatformStartResult(user.request.id, true, 1L), "user accepted");

        WifiScanResultGate.RequestDecision during =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 5_000L);
        check(during.decision == WifiScanResultGate.DECISION_COALESCE,
                "guest waits on active user scan");

        // Complete with an empty fresh result so there is no fresh-cache reuse path.
        check(gate.acceptBroadcast(2_000L, true, false, -1L, gate.beginRead())
                == WifiScanResultGate.RESULT_EMPTY_FRESH, "user empty fresh");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_EMPTY_FRESH,
                "user completed");
        check(gate.hasFreshResults() == false, "empty result is not reusable cache");

        // This call was coalesced before completion; it must now finish if still active.
        // (In the implementation it completed with the user task.)
        check(during.request.completionStatus == WifiScanResultGate.RESULT_EMPTY_FRESH,
                "coalesced guest completed with user task");

        WifiScanResultGate.RequestDecision guard =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 10_000L);
        check(guard.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "post-user protection window pauses background");
        check("foreground_guard".equals(guard.reason), "guard reason");
        check(gate.foregroundGuardUntilMs() == 32_000L, "guard extended after fresh");

        WifiScanResultGate.RequestDecision resumed =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 33_000L);
        check(resumed.decision == WifiScanResultGate.DECISION_START,
                "background resumes after guard");
        check(gate.onPlatformStartResult(resumed.request.id, true, 33_001L), "bg accepted");

        System.out.println("WifiGuestScanPauseResumeTest: ok (MOCK)");
    }
}