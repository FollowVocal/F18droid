package dev.idroid.panel;

/** MOCK: R117.1.2.4 fresh cache age is tracked and exposed for display/reuse logs. */
public final class WifiScanCacheAgeDisplayTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        check(gate.freshAgeMs(0L) == -1L, "no cache before first fresh result");
        check(gate.freshAgeMs(1_000L) == -1L, "still no cache before first fresh result");

        WifiScanResultGate.RequestDecision bg =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(bg.decision == WifiScanResultGate.DECISION_START, "initial scan");
        check(gate.onPlatformStartResult(bg.request.id, true, 1L), "accepted");
        check(gate.acceptBroadcast(1_000L, true, true, 1_000L, gate.beginRead())
                == WifiScanResultGate.RESULT_FRESH, "fresh at 1s");
        check(gate.freshAgeMs(1_000L) == 0L, "age zero");
        check(gate.freshAgeMs(16_000L) == 15_000L, "age 15s");
        check(gate.freshAgeMs(31_000L) == 30_000L, "age 30s");
        check(gate.freshAgeMs(32_000L) == 31_000L, "age 31s");

        WifiScanResultGate.RequestDecision within =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 31_000L);
        check(within.decision == WifiScanResultGate.DECISION_REUSE_CACHE,
                "fresh cache reused at 30s boundary");
        check(within.cachedAtMs == 1_000L, "cachedAtMs preserved for age display");
        check(within.request.cachedAtMs == 1_000L, "request records cachedAtMs");
        check(within.request.completionStatus == WifiScanResultGate.RESULT_CACHE_REUSED,
                "cache reuse completion");

        WifiScanResultGate.RequestDecision expired =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 32_000L);
        check(expired.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "expired cache does not get reused as fresh");
        check("guest_min_interval".equals(expired.reason), "defer reason");

        // A throttled/failed scan must not reset cache age or make cache fresh.
        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 40_000L);
        check(user.decision == WifiScanResultGate.DECISION_START, "user starts");
        check(gate.onPlatformStartResult(user.request.id, true, 40_001L), "accepted");
        check(gate.acceptBroadcast(41_000L, false, true, 1_000L, gate.beginRead())
                == WifiScanResultGate.RESULT_SYSTEM_THROTTLED, "system throttled");
        check(gate.freshAgeMs(41_000L) == 40_000L,
                "system throttle keeps old cache age, no fake fresh");
        check(gate.lastFreshRequestId() == bg.request.id,
                "fresh attribution still points to last real result");

        System.out.println("WifiScanCacheAgeDisplayTest: ok (MOCK)");
    }
}