// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline user foreground scan test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiUserForegroundScanTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(2_000L, 5_000L, 30_000L, 10_000L);
        gate.noteBaseline(1_000L);

        WifiScanResultGate.RequestDecision first = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(first.decision == WifiScanResultGate.DECISION_START, "user first request starts");
        check(gate.onPlatformStartResult(first.request.id, true, 1_000L), "platform accepted");
        int read = gate.beginRead();
        check(gate.acceptBroadcast(1_100L, false, true, 9_999L, read)
                == WifiScanResultGate.RESULT_SYSTEM_THROTTLED, "system throttle outcome");
        check(first.request.completionStatus == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "system throttle completion recorded");
        check(!gate.hasFreshResults() && gate.lastResultTimestampMs() == 1_000L,
                "system throttle publishes no fresh result");
        check(gate.currentGeneration() == 0, "system throttle does not advance generation");

        WifiScanResultGate.RequestDecision early = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 2_500L);
        check(early.decision == WifiScanResultGate.DECISION_USER_THROTTLED,
                "user repeat inside 2s cooldown throttled");
        check(early.request.completionStatus == WifiScanResultGate.RESULT_LOCAL_THROTTLED,
                "local throttle recorded separately");

        WifiScanResultGate.RequestDecision boundary = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 3_000L);
        check(boundary.decision == WifiScanResultGate.DECISION_START,
                "user cooldown measured from accepted request only");
        check(gate.onPlatformStartResult(boundary.request.id, true, 3_000L), "accepted 2");
        read = gate.beginRead();
        check(gate.acceptBroadcast(3_100L, true, true, 2_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "user fresh result");
        check(boundary.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "fresh completion recorded");
        check(boundary.request.resultGeneration == 1, "generation recorded on request");
        check(gate.hasFreshResults() && gate.freshAgeMs(3_500L) == 400L,
                "fresh age available for cache label");

        WifiScanResultGate.RequestDecision repeat = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 4_000L);
        check(repeat.decision == WifiScanResultGate.DECISION_USER_THROTTLED,
                "repeat inside cooldown throttled");

        // After cooldown, a genuinely fresh result younger than user reuse window is reused.
        WifiScanResultGate.RequestDecision reuse = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 5_000L);
        check(reuse.decision == WifiScanResultGate.DECISION_REUSE_CACHE,
                "user reuses recent genuine result");
        check(reuse.decision == WifiScanResultGate.DECISION_REUSE_CACHE
                && reuse.request.completionStatus == WifiScanResultGate.RESULT_CACHE_REUSED,
                "reuse completion recorded");
        check(reuse.cachedAtMs == 3_100L, "cache timestamp exposed to user UI");
        check(reuse.request.cachedAtMs == 3_100L, "request records cache timestamp");

        WifiScanResultGate.RequestDecision reuse2 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 7_000L);
        check(reuse2.decision == WifiScanResultGate.DECISION_REUSE_CACHE,
                "second user reuse allowed after cooldown");

        // At 9s the fresh result is 5.9s old: too old to reuse, so a real scan starts.
        WifiScanResultGate.RequestDecision scanAgain = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 9_000L);
        check(scanAgain.decision == WifiScanResultGate.DECISION_START,
                "user starts new scan when cache exceeds user reuse window");
        check(gate.onPlatformStartResult(scanAgain.request.id, true, 9_000L), "accepted 3");
        read = gate.beginRead();
        check(gate.acceptBroadcast(9_100L, true, true, 3_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "user fresh scan 3");
        check(scanAgain.request.resultGeneration == 2, "generation increments to 2");

        check(WifiScanResultGate.sourceName(WifiScanResultGate.SOURCE_USER_FOREGROUND)
                .equals("user_foreground"), "source label");
        System.out.println("WifiUserForegroundScanTest: ok (MOCK)");
    }
}
