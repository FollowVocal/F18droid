// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline scan generation test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanGenerationTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);

        WifiScanResultGate.RequestDecision first = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(first.decision == WifiScanResultGate.DECISION_START, "first request starts");
        check(gate.onPlatformStartResult(first.request.id, true, 1_000L), "accepted");
        int readOld = gate.beginRead();
        check(readOld == 0, "initial generation 0");
        check(gate.acceptBroadcast(1_100L, true, true, 1_000L, readOld)
                == WifiScanResultGate.RESULT_FRESH, "fresh gen 1");
        check(gate.acceptPublication(1), "publication gen 1 accepted");
        check(!gate.acceptPublication(1), "same generation not published twice");
        check(!gate.acceptPublication(0), "initial cached generation cannot follow fresh");

        WifiScanResultGate.RequestDecision second = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 12_000L);
        check(second.decision == WifiScanResultGate.DECISION_START, "second request starts");
        check(gate.onPlatformStartResult(second.request.id, true, 12_000L), "accepted 2");
        int read2 = gate.beginRead();
        check(read2 == 1, "read captures generation 1");
        check(gate.acceptBroadcast(12_100L, true, true, 2_000L, read2)
                == WifiScanResultGate.RESULT_FRESH, "fresh gen 2");
        check(gate.acceptPublication(2), "publication gen 2 accepted");
        check(!gate.acceptPublication(1), "older generation 1 rejected");
        check(!gate.acceptPublication(2), "duplicate generation 2 rejected");

        // A snapshot read at generation 1 finishes after the generation 2 result was
        // accepted. It must be ignored even if it claims a newer timestamp.
        int staleRead = read2;
        check(gate.acceptBroadcast(12_500L, true, true, 9_999L, staleRead)
                == WifiScanResultGate.RESULT_STALE_IGNORED, "stale snapshot ignored");
        check(gate.lastResultTimestampMs() == 2_000L, "stale snapshot did not move baseline");
        check(gate.currentGeneration() == 2, "stale snapshot did not advance generation");
        check(!gate.acceptPublication(2), "duplicate still rejected after stale snapshot");

        // Concurrent callbacks: newer read (gen 2) accepted, older read rejected.
        int concurrentOld = gate.beginRead();
        check(gate.acceptBroadcast(13_000L, true, true, 3_000L, concurrentOld)
                == WifiScanResultGate.RESULT_FRESH, "newer read accepted as gen 3");
        GcWait.noop();
        check(gate.acceptBroadcast(13_100L, true, true, 4_000L, concurrentOld)
                == WifiScanResultGate.RESULT_STALE_IGNORED, "older concurrent read rejected");
        check(gate.lastResultTimestampMs() == 3_000L, "newer timestamp preserved");
        check(gate.acceptPublication(3), "gen 3 publication accepted");
        check(!gate.acceptPublication(2), "gen 2 publication rejected");

        // Permission invalidation advances generation beyond any recorded publication.
        int invalidated = gate.invalidateForPermission(14_000L);
        check(invalidated == 4, "invalidation advances to gen 4");
        check(!gate.acceptPublication(3), "pre-invalidation generation rejected");
        check(gate.acceptPublication(4), "empty permission table generation accepted");
        check(gate.acceptBroadcast(14_100L, true, true, 5_000L, 3)
                == WifiScanResultGate.RESULT_STALE_IGNORED, "pre-invalidation read rejected");

        System.out.println("WifiScanGenerationTest: ok (MOCK)");
    }

    private static final class GcWait {
        static void noop() {}
    }
}
