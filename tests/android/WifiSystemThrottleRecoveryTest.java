package dev.idroid.panel;

/** MOCK: R117.1.2.4 distinguishes startScan false, local budget and system throttle. */
public final class WifiSystemThrottleRecoveryTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();

        // startScan() == false is START_FAILED, never SYSTEM_THROTTLED.
        WifiScanResultGate.RequestDecision failed =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 0L);
        check(failed.decision == WifiScanResultGate.DECISION_START, "attempt accepted locally");
        check(gate.onPlatformStartResult(failed.request.id, false, 1L) == false,
                "platform returned false");
        check(failed.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED,
                "false is RESULT_START_FAILED");
        check(failed.request.completionStatus != WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "false not mislabeled as system throttle");
        check(gate.currentGeneration() == 0, "failed start does not publish a generation");
        check(gate.freshAgeMs(10_000L) == -1L, "no fresh result exists");

        // Android's updated=false broadcast is the only path to SYSTEM_THROTTLED.
        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 11_000L);
        check(user.decision == WifiScanResultGate.DECISION_START, "retry starts");
        check(user.request.retryAttempt == 1, "single retry is used");
        check(gate.onPlatformStartResult(user.request.id, true, 11_001L), "accepted true");
        int throttled = gate.acceptBroadcast(12_000L, false, true, 100L,
                gate.beginRead());
        check(throttled == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "updated=false maps to SYSTEM_THROTTLED");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "request records system throttle");
        check(gate.requestCount() == 2L, "no automatic retry request was scheduled");
        check(gate.freshAgeMs(20_000L) == -1L, "throttled broadcast is not fresh");
        check(gate.currentGeneration() == 0, "throttle does not advance generation");

        System.out.println("WifiSystemThrottleRecoveryTest: ok (MOCK)");
    }
}