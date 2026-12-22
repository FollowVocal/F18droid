// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline scan-result freshness test; no Android runtime or hardware.
package dev.idroid.panel;

public final class WifiScanResultFreshnessTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L);
        gate.noteBaseline(1000L);
        check(gate.lastResultTimestampMs() == 1000L, "baseline recorded");

        // A broadcast with resultsUpdated=false is never fresh, even with a newer timestamp.
        check(gate.acceptBroadcast(2000L, false, true, 2000L) == WifiScanResultGate.RESULT_NONE,
                "resultsUpdated false ignored when not awaiting");

        // A normal user scan: startScan accepted, then updated broadcast with newer timestamp.
        check(gate.beginRequest(1000L), "request accepted");
        check(gate.awaitingFresh(), "gate awaits broadcast");
        check(gate.acceptBroadcast(1100L, true, true, 1000L) == WifiScanResultGate.RESULT_CACHE,
                "same timestamp is cached, not fresh");
        check(!gate.awaitingFresh(), "broadcast completes the wait");

        check(gate.beginRequest(12_000L), "later request accepted");
        check(gate.acceptBroadcast(12_100L, true, true, 2000L) == WifiScanResultGate.RESULT_FRESH,
                "newer timestamp is fresh");
        check(gate.lastResultTimestampMs() == 2000L, "fresh timestamp advances baseline");

        // Old cache replay while expecting fresh results is explicitly detected as CACHE.
        check(gate.beginRequest(23_000L), "request 3 accepted");
        check(gate.acceptBroadcast(23_100L, true, true, 2000L) == WifiScanResultGate.RESULT_CACHE,
                "replayed cache is not fresh");

        // Throttled platform broadcast (resultsUpdated=false while waiting).
        check(gate.beginRequest(34_000L), "request 4 accepted");
        check(gate.acceptBroadcast(34_100L, false, true, 9999L)
                == WifiScanResultGate.RESULT_THROTTLED,
                "resultsUpdated false while awaiting is throttled");
        check(!gate.awaitingFresh(), "throttled broadcast ends wait");

        // Fresh empty table is valid only when Android says results were updated for a request.
        check(gate.beginRequest(45_000L), "request 5 accepted");
        check(gate.acceptBroadcast(45_100L, true, false, -1L)
                == WifiScanResultGate.RESULT_EMPTY_FRESH,
                "empty fresh result acknowledged");
        check(gate.acceptBroadcast(46_000L, true, false, -1L) == WifiScanResultGate.RESULT_NONE,
                "unsolicited empty result is ignored");

        // Timeout path cancels waiting; a later old broadcast cannot be promoted to fresh.
        check(gate.beginRequest(56_000L), "request 6 accepted");
        gate.cancelRequest();
        check(!gate.awaitingFresh(), "timeout cancels wait");
        check(gate.acceptBroadcast(72_000L, true, true, 2000L) == WifiScanResultGate.RESULT_CACHE,
                "old result after timeout stays cache");

        // hasResults=false with older/equal timestamp does not matter: empty path requires expecting.
        check(gate.acceptBroadcast(80_000L, true, false, -1L) == WifiScanResultGate.RESULT_NONE,
                "empty broadcast without request is ignored");

        System.out.println("WifiScanResultFreshnessTest: ok (MOCK)");
    }
}