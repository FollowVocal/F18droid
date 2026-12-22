// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline scan-request arbitration test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanRequestArbitrationTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);

        // Guest wifid/locationd scans every 6 seconds. Only real Android scans are counted.
        long t = 0L;
        WifiScanResultGate.RequestDecision d = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, t);
        check(d.decision == WifiScanResultGate.DECISION_START, "guest initial scan starts");
        check(d.request.source == WifiScanResultGate.SOURCE_GUEST_BACKGROUND, "source recorded");
        check(d.request.requestAtMs == 0L && d.request.dispatchAtMs == 0L, "request/dispatch times");
        check(gate.onPlatformStartResult(d.request.id, true, 0L), "platform accepted guest scan");
        int read = gate.beginRead();
        check(gate.acceptBroadcast(1_000L, true, true, 1_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "guest fresh result");
        check(d.request.completionStatus == WifiScanResultGate.RESULT_FRESH, "guest completion status");
        check(d.request.resultGeneration == 1, "guest generation recorded");

        // 6s..30s: guest reuses the fresh real result instead of starting Android again.
        for (long guestAt = 6_000L; guestAt <= 30_000L; guestAt += 6_000L) {
            WifiScanResultGate.RequestDecision bg = gate.request(
                    WifiScanResultGate.SOURCE_GUEST_BACKGROUND, guestAt);
            check(bg.decision == WifiScanResultGate.DECISION_REUSE_CACHE,
                    "guest periodic reuses cache at " + guestAt);
            check(bg.cachedAtMs == 1_000L, "cache timestamp exposed at " + guestAt);
            check(bg.request.completionStatus == WifiScanResultGate.RESULT_CACHE_REUSED,
                    "guest history records cache reuse");
        }

        // At 36s guest cache is stale and starts a new scan; it finishes before the user click.
        WifiScanResultGate.RequestDecision g2 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 36_000L);
        check(g2.decision == WifiScanResultGate.DECISION_START, "guest stale cache starts scan");
        check(gate.onPlatformStartResult(g2.request.id, true, 36_000L), "guest scan 2 accepted");
        read = gate.beginRead();
        check(gate.acceptBroadcast(36_200L, true, true, 2_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "guest scan 2 fresh");

        // User taps at 43s: guest last dispatched at 36s and its 10s cooldown must not
        // consume or shift the user's independent cooldown slot.
        WifiScanResultGate.RequestDecision user = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 43_000L);
        check(user.decision == WifiScanResultGate.DECISION_START,
                "user scan starts despite recent guest dispatch");
        check(user.request.source == WifiScanResultGate.SOURCE_USER_FOREGROUND,
                "user source recorded");
        check(user.request.requestAtMs == 43_000L, "user request timestamp recorded");
        check(gate.onPlatformStartResult(user.request.id, true, 43_000L),
                "platform accepted user scan");
        read = gate.beginRead();
        check(gate.acceptBroadcast(43_500L, true, true, 3_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "user fresh result");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "user completion is FRESH");
        check(user.request.resultGeneration == 3, "user result generation");
        check(gate.lastResultTimestampMs() == 3_000L, "baseline advanced by user scan");

        // A guest request after the user scan reuses the shared real result.
        WifiScanResultGate.RequestDecision afterUser = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 47_000L);
        check(afterUser.decision == WifiScanResultGate.DECISION_REUSE_CACHE,
                "guest shares fresh result after user scan");
        check(afterUser.cachedAtMs == 43_500L, "shared cache freshness timestamp");

        // User repeat inside the 10s user window is throttled locally; guest never was.
        WifiScanResultGate.RequestDecision repeat = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 43_501L);
        check(repeat.decision == WifiScanResultGate.DECISION_USER_THROTTLED,
                "user repeat is locally throttled");
        check(repeat.request.completionStatus == WifiScanResultGate.RESULT_LOCAL_THROTTLED,
                "local throttle recorded");

        // A platform start failure is recorded accurately and does not invent results.
        WifiScanResultGate.RequestDecision u2 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 53_000L);
        check(u2.decision == WifiScanResultGate.DECISION_START, "user 10s boundary start");
        check(!gate.onPlatformStartResult(u2.request.id, false, 53_000L),
                "platform refusal reported");
        check(u2.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED,
                "start failure recorded");
        check(!gate.awaitingFresh(), "start failure ends active task");

        // Guest continues independently after a user start failure.
        WifiScanResultGate.RequestDecision guestAfterFail = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 54_000L);
        check(guestAfterFail.decision == WifiScanResultGate.DECISION_REUSE_CACHE,
                "guest unaffected by user start failure and cooldown");

        System.out.println("WifiScanRequestArbitrationTest: ok (MOCK)");
    }
}
