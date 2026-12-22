// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline scan lifecycle test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanLifecycleTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);

        // Guest scan works, then guest background stops for a while.
        WifiScanResultGate.RequestDecision g1 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(g1.decision == WifiScanResultGate.DECISION_START, "guest starts");
        check(gate.onPlatformStartResult(g1.request.id, true, 0L), "guest accepted");
        int read = gate.beginRead();
        check(gate.acceptBroadcast(500L, true, true, 1_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "guest fresh");
        check(gate.acceptPublication(1), "gen 1 published");

        // Guest periodic reuse still works before it stops.
        check(gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 6_000L).decision
                == WifiScanResultGate.DECISION_REUSE_CACHE, "guest reuse");

        // Guest starts another scan at 40s, but it times out. No retry loop exists.
        WifiScanResultGate.RequestDecision g2 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 40_000L);
        check(g2.decision == WifiScanResultGate.DECISION_START, "guest scan 2 starts");
        check(gate.onPlatformStartResult(g2.request.id, true, 40_000L), "guest scan 2 accepted");
        check(gate.timeout(55_000L) == WifiScanResultGate.RESULT_TIMEOUT, "guest scan times out");
        check(g2.request.completionStatus == WifiScanResultGate.RESULT_TIMEOUT,
                "timeout recorded on request");
        check(!gate.awaitingFresh(), "timeout clears active task");
        check(gate.requestCount() == 3L, "timeout did not schedule a retry request");

        // Late old cached broadcast after timeout stays cache.
        check(gate.acceptBroadcast(55_100L, true, true, 1_000L, gate.beginRead())
                == WifiScanResultGate.RESULT_CACHE, "late old broadcast stays cache");
        check(gate.currentGeneration() == 1 && gate.hasFreshResults(),
                "prior fresh cache unchanged");

        // Guest periodic scans stop entirely; user foreground still works independently.
        WifiScanResultGate.RequestDecision u = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 70_000L);
        check(u.decision == WifiScanResultGate.DECISION_START,
                "user starts with guest background stopped");
        check(gate.onPlatformStartResult(u.request.id, true, 70_000L), "user accepted");
        read = gate.beginRead();
        check(gate.acceptBroadcast(70_100L, true, true, 3_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "user fresh without guest");
        check(gate.acceptPublication(2), "gen 2 published");

        // Active user + coalesced guest are cleared by shutdown; late callbacks cannot publish.
        WifiScanResultGate.RequestDecision u2 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 81_000L);
        check(u2.decision == WifiScanResultGate.DECISION_START, "user 2 starts");
        WifiScanResultGate.RequestDecision g3 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 81_100L);
        check(g3.decision == WifiScanResultGate.DECISION_COALESCE, "guest coalesces onto user 2");
        int shutdownGen = gate.shutdown(81_500L);
        check(shutdownGen == 3, "shutdown advances generation");
        check(!gate.awaitingFresh(), "shutdown clears active task");
        check(u2.request.completionStatus == WifiScanResultGate.RESULT_CANCELLED
                && g3.request.completionStatus == WifiScanResultGate.RESULT_CANCELLED,
                "shutdown cancels pending requests");
        check(!gate.hasFreshResults() && gate.freshAgeMs(82_000L) == -1L,
                "shutdown drops fresh-cache reuse");
        check(!gate.acceptPublication(2), "pre-shutdown generation rejected");
        check(gate.acceptPublication(3), "shutdown generation accepted");
        check(gate.acceptBroadcast(82_000L, true, true, 4_000L, 2)
                == WifiScanResultGate.RESULT_STALE_IGNORED, "pre-shutdown read ignored");

        // Defensive no-ops and invalid source.
        check(gate.timeout(90_000L) == WifiScanResultGate.RESULT_NONE, "timeout without active is no-op");
        check(gate.cancelRequest(90_000L, WifiScanResultGate.RESULT_CANCELLED)
                == WifiScanResultGate.RESULT_NONE, "cancel without active is no-op");
        check(gate.request(WifiScanResultGate.SOURCE_NONE, 90_000L).decision
                == WifiScanResultGate.DECISION_INVALID, "unknown source rejected");
        check(!gate.acceptPublication(-1), "negative generation rejected");

        System.out.println("WifiScanLifecycleTest: ok (MOCK)");
    }
}
