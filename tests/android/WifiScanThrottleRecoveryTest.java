// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline throttle-recovery test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanThrottleRecoveryTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        check(WifiScanResultGate.RESULT_SYSTEM_THROTTLED == WifiScanResultGate.RESULT_THROTTLED,
                "system throttle keeps compatibility result value");
        check(WifiScanResultGate.RESULT_SYSTEM_THROTTLED
                != WifiScanResultGate.RESULT_LOCAL_THROTTLED,
                "system throttle and local throttle are distinct outcomes");

        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);
        WifiScanResultGate.RequestDecision r1 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(r1.decision == WifiScanResultGate.DECISION_START, "request starts");
        check(gate.onPlatformStartResult(r1.request.id, true, 1_000L), "accepted");
        int read = gate.beginRead();
        check(gate.acceptBroadcast(1_100L, false, true, 9_999L, read)
                == WifiScanResultGate.RESULT_SYSTEM_THROTTLED, "system throttled outcome");
        check(r1.request.completionStatus == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "request completed SYSTEM_THROTTLED");
        check(!gate.awaitingFresh(), "system throttle clears active wait");
        check(!gate.hasFreshResults() && gate.lastResultTimestampMs() == -1L,
                "no fabricated fresh result");

        WifiScanResultGate.RequestDecision local = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_500L);
        check(local.decision == WifiScanResultGate.DECISION_USER_THROTTLED,
                "local cooldown still rejects fast repeat");
        check(local.request.completionStatus == WifiScanResultGate.RESULT_LOCAL_THROTTLED,
                "local rejection recorded distinctly");
        check(gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 10_999L).decision
                == WifiScanResultGate.DECISION_USER_THROTTLED, "throttled repeat did not shift cooldown");

        // Recovery at the 10s boundary from the original accepted request.
        WifiScanResultGate.RequestDecision r2 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 11_000L);
        check(r2.decision == WifiScanResultGate.DECISION_START, "recovered at 10s boundary");
        check(gate.onPlatformStartResult(r2.request.id, true, 11_000L), "accepted 2");
        read = gate.beginRead();
        check(gate.acceptBroadcast(11_100L, true, true, 2_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "fresh after throttle recovery");
        check(gate.hasFreshResults() && gate.lastResultTimestampMs() == 2_000L,
                "fresh state restored");
        check(gate.currentGeneration() == 1, "generation advanced once");

        // WifiManager.startScan() returning false is a start failure, not success.
        WifiScanResultGate.RequestDecision r3 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 22_000L);
        check(r3.decision == WifiScanResultGate.DECISION_START, "request 3 starts");
        check(!gate.onPlatformStartResult(r3.request.id, false, 22_000L), "platform refused");
        check(r3.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED,
                "start refusal recorded");
        check(!gate.awaitingFresh(), "refusal clears active wait");
        check(gate.currentGeneration() == 1 && gate.hasFreshResults(),
                "refusal preserves prior fresh table without forging new");
        check(gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 22_001L).decision
                == WifiScanResultGate.DECISION_USER_THROTTLED, "refusal keeps cooldown");

        WifiScanResultGate.RequestDecision r4 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 32_000L);
        check(r4.decision == WifiScanResultGate.DECISION_START, "request 4 after cooldown");
        check(gate.onPlatformStartResult(r4.request.id, true, 32_000L), "accepted 4");
        read = gate.beginRead();
        check(gate.acceptBroadcast(32_100L, true, true, 3_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "fresh after refusal recovery");
        check(gate.currentGeneration() == 2, "generation 2");

        System.out.println("WifiScanThrottleRecoveryTest: ok (MOCK)");
    }
}
