package dev.idroid.panel;

/** MOCK: R117.1.2.4 budget generation stays monotonic and stale snapshots lose. */
public final class WifiScanBudgetGenerationTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision bg =
                gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(bg.decision == WifiScanResultGate.DECISION_START, "background start");
        check(gate.onPlatformStartResult(bg.request.id, true, 1L), "bg accepted");
        check(gate.acceptBroadcast(1_000L, true, true, 1_000L, gate.beginRead())
                == WifiScanResultGate.RESULT_FRESH, "fresh gen1");
        check(gate.currentGeneration() == 1, "gen=1");

        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 5_000L);
        check(user.decision == WifiScanResultGate.DECISION_START, "user start");
        check(user.request.resultGeneration == -1, "no result generation before completion");
        check(user.request.baselineTimestampMs == 1_000L, "baseline from gen1");
        int readBeforeUser = gate.beginRead();
        check(readBeforeUser == 1, "read generation captured before table read");
        check(gate.onPlatformStartResult(user.request.id, true, 5_001L), "user accepted");

        // Another publication finishes first (gen2); this older read is rejected.
        check(gate.acceptBroadcast(7_000L, true, true, 2_000L, readBeforeUser)
                == WifiScanResultGate.RESULT_FRESH, "gen2 fresh");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "user completed with gen2");
        check(user.request.resultGeneration == 2, "user resultGeneration=2");
        int stale = gate.acceptBroadcast(8_000L, true, true, 3_000L, readBeforeUser);
        check(stale == WifiScanResultGate.RESULT_STALE_IGNORED,
                "older read cannot overwrite gen2");
        check(gate.currentGeneration() == 2, "stale result does not advance generation");

        check(gate.acceptPublication(1) == true, "first publication accepted");
        check(gate.acceptPublication(1) == false, "duplicate gen1 rejected");
        check(gate.acceptPublication(0) == false, "older gen0 rejected");
        check(gate.acceptPublication(2) == true, "gen2 accepted");
        check(gate.acceptPublication(1) == false, "older gen1 rejected");
        check(gate.acceptPublication(3) == true, "newer gen3 accepted");
        check(gate.publishedGeneration() == 3, "published generation monotonic");

        // External fresh broadcast advances generation without satisfying a user request.
        int external = gate.acceptBroadcast(9_000L, true, true, 5_000L,
                gate.beginRead());
        check(external == WifiScanResultGate.RESULT_FRESH, "external fresh accepted");
        check(gate.currentGeneration() == 3, "generation 3 for external fresh");
        check(gate.lastFreshRequestId() == -1L, "external fresh has no request id");
        check(gate.lastFreshSource() == WifiScanResultGate.FRESH_SOURCE_EXTERNAL,
                "external source attributed");
        check("external_broadcast".equals(WifiScanResultGate.freshAttributionName(
                gate.lastFreshSource(), gate.lastFreshRequestId())), "external name");

        System.out.println("WifiScanBudgetGenerationTest: ok (MOCK)");
    }
}