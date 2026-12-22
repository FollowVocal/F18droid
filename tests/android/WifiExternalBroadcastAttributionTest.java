package dev.idroid.panel;

/** MOCK: R117.1.2.4 external broadcasts update shared cache without user attribution. */
public final class WifiExternalBroadcastAttributionTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        int external = gate.acceptBroadcast(1_000L, true, true, 5_000L,
                gate.beginRead());
        check(external == WifiScanResultGate.RESULT_FRESH, "external fresh accepted");
        check(gate.currentGeneration() == 1, "shared cache generation advanced");
        check(gate.lastFreshSource() == WifiScanResultGate.FRESH_SOURCE_EXTERNAL,
                "source external");
        check(gate.lastFreshRequestId() == -1L, "not attributed to any user request");
        check("external_broadcast".equals(WifiScanResultGate.freshAttributionName(
                gate.lastFreshSource(), gate.lastFreshRequestId())), "external attribution");
        check(gate.freshAgeMs(1_000L) == 0L, "cache age visible");
        check(gate.requestCount() == 0L, "external broadcast creates no request record");

        // A user tap after an external fresh table still starts a real scan in production.
        WifiScanResultGate.RequestDecision user =
                gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 3_000L);
        check(user.decision == WifiScanResultGate.DECISION_START,
                "user starts rather than reusing external cache");
        check(user.request.baselineTimestampMs == 5_000L,
                "user baseline comes from shared table");
        check(gate.onPlatformStartResult(user.request.id, true, 3_001L), "user accepted");
        int notFresh = gate.acceptBroadcast(4_000L, true, true, 5_000L,
                gate.beginRead());
        check(notFresh == WifiScanResultGate.RESULT_CACHE,
                "external timestamp equal to baseline is not user fresh");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_CACHE,
                "user request not falsely FRESH");
        check(gate.currentGeneration() == 1, "cache does not advance generation");

        // A stale broadcast while another app updates the table cannot overwrite gen2.
        WifiScanResultGate g2 = new WifiScanResultGate();
        int read = g2.beginRead();
        check(g2.acceptBroadcast(1_000L, true, true, 5_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "g2 external gen1");
        int late = g2.acceptBroadcast(2_000L, true, true, 6_000L, read);
        check(late == WifiScanResultGate.RESULT_STALE_IGNORED,
                "external old read does not overwrite newer generation");

        System.out.println("WifiExternalBroadcastAttributionTest: ok (MOCK)");
    }
}