// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline stale-publication test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanStalePublicationTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 0L, 30_000L, 10_000L);
        gate.noteBaseline(5_000L);

        WifiScanResultGate.RequestDecision r = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(r.decision == WifiScanResultGate.DECISION_START, "request 1 starts");
        int read = gate.beginRead();
        check(gate.acceptBroadcast(1_100L, true, true, 5_000L, read)
                == WifiScanResultGate.RESULT_CACHE, "equal timestamp is cache");
        check(!gate.hasFreshResults() && gate.lastResultTimestampMs() == 5_000L,
                "cache did not become fresh");

        r = gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 12_000L);
        check(r.decision == WifiScanResultGate.DECISION_START, "request 2 starts");
        read = gate.beginRead();
        check(gate.acceptBroadcast(12_100L, false, true, 9_999L, read)
                == WifiScanResultGate.RESULT_SYSTEM_THROTTLED, "updated=false is throttle");
        check(!gate.hasFreshResults() && gate.lastResultTimestampMs() == 5_000L,
                "throttle keeps old baseline");
        check(gate.currentGeneration() == 0, "throttle does not advance generation");

        r = gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 23_000L);
        check(r.decision == WifiScanResultGate.DECISION_START, "request 3 starts");
        read = gate.beginRead();
        check(gate.acceptBroadcast(23_100L, true, true, 4_000L, read)
                == WifiScanResultGate.RESULT_CACHE, "older timestamp is cache");
        check(gate.lastResultTimestampMs() == 5_000L, "older timestamp cannot lower baseline");

        r = gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 34_000L);
        check(gate.acceptBroadcast(34_100L, true, true, 5_000L, gate.beginRead())
                == WifiScanResultGate.RESULT_CACHE, "replayed old cache is cache");

        // A fresh empty table completes the request but cannot be reused as fresh cache.
        r = gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 45_000L);
        check(r.decision == WifiScanResultGate.DECISION_START, "request 5 starts");
        read = gate.beginRead();
        check(gate.acceptBroadcast(45_100L, true, false, -1L, read)
                == WifiScanResultGate.RESULT_EMPTY_FRESH, "empty fresh acknowledged");
        check(gate.currentGeneration() == 1, "empty fresh advances generation");
        check(!gate.hasFreshResults(), "empty table is not cache-reusable");
        check(gate.freshAgeMs(45_200L) == -1L, "no fresh cache age for empty table");
        check(gate.lastResultTimestampMs() == 5_000L, "empty fresh keeps timestamp baseline");

        // Next real updated result with newer timestamp is fresh.
        r = gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 56_000L);
        check(r.decision == WifiScanResultGate.DECISION_START, "request 6 starts");
        read = gate.beginRead();
        check(gate.acceptBroadcast(56_100L, true, true, 5_001L, read)
                == WifiScanResultGate.RESULT_FRESH, "newer timestamp is fresh");
        check(gate.hasFreshResults() && gate.lastResultTimestampMs() == 5_001L,
                "fresh baseline advanced");
        check(gate.currentGeneration() == 2, "generation 2");
        check(gate.acceptBroadcast(57_000L, true, true, 5_001L, gate.beginRead())
                == WifiScanResultGate.RESULT_CACHE, "unsolicited old cache still cache");
        check(gate.currentGeneration() == 2, "unsolicited cache does not advance generation");

        // Timeout then late cached broadcast must not be promoted to fresh.
        r = gate.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 67_000L);
        check(r.decision == WifiScanResultGate.DECISION_START, "request 7 starts");
        check(gate.timeout(82_000L) == WifiScanResultGate.RESULT_TIMEOUT, "timeout ends wait");
        check(gate.acceptBroadcast(83_000L, true, true, 5_001L, gate.beginRead())
                == WifiScanResultGate.RESULT_CACHE, "late cache after timeout is cache");
        check(gate.currentGeneration() == 2 && gate.lastResultTimestampMs() == 5_001L,
                "late cache changed nothing");

        System.out.println("WifiScanStalePublicationTest: ok (MOCK)");
    }
}
