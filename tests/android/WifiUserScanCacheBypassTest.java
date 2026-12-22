package dev.idroid.panel;

/** MOCK: R117.1.2.4 explicit user refresh bypasses fresh Guest cache. */
public final class WifiUserScanCacheBypassTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision bg =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(bg.decision == WifiScanResultGate.DECISION_START, "background init");
        check(gate.onPlatformStartResult(bg.request.id, true, 1L), "background accepted");
        check(gate.acceptBroadcast(1_000L, true, true, 1_000L, gate.beginRead())
                == WifiScanResultGate.RESULT_FRESH, "guest fresh");
        check(gate.hasFreshResults(), "cache is fresh");
        check(gate.freshAgeMs(5_000L) == 4_000L, "cache age is observable");

        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 5_000L);
        check(user.decision != WifiScanResultGate.DECISION_REUSE_CACHE,
                "user request must not be swallowed by guest cache");
        check(user.decision == WifiScanResultGate.DECISION_START, "user scan start");
        check(user.request.baselineTimestampMs == 1_000L, "baseline is guest timestamp");
        check(gate.onPlatformStartResult(user.request.id, true, 5_001L), "user accepted");

        // An old table returned by Android must not be called fresh for the user request.
        int stale = gate.acceptBroadcast(6_000L, true, true, 1_000L, gate.beginRead());
        check(stale == WifiScanResultGate.RESULT_CACHE, "same timestamp is cache");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_CACHE,
                "user request completed as cache, not fresh");
        check(gate.currentGeneration() == 1, "generation did not advance for cache");

        // A genuinely newer timestamp completes the explicit refresh.
        WifiScanResultGate.RequestDecision user2 =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 20_000L);
        check(user2.decision == WifiScanResultGate.DECISION_START, "user retry/new scan starts");
        check(user2.request.retryAttempt == 1, "user cache failure allowed one retry");
        check(gate.onPlatformStartResult(user2.request.id, true, 20_001L), "user2 accepted");
        int fresh = gate.acceptBroadcast(21_000L, true, true, 2_000L, gate.beginRead());
        check(fresh == WifiScanResultGate.RESULT_FRESH, "new user result fresh");
        check(user2.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "user2 completed fresh");
        check(user2.request.resultGeneration == 2, "generation timed with request");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_CACHE,
                "original user failure record remains");

        System.out.println("WifiUserScanCacheBypassTest: ok (MOCK)");
    }
}