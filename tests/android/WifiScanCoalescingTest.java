// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline scan coalescing test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanCoalescingTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);

        WifiScanResultGate.RequestDecision user = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(user.decision == WifiScanResultGate.DECISION_START, "first user tap starts");
        WifiScanResultGate.RequestDecision tap2 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_500L);
        check(tap2.decision == WifiScanResultGate.DECISION_USER_THROTTLED,
                "second user tap inside cooldown is locally throttled, not a scan");
        WifiScanResultGate.RequestDecision guest1 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 1_600L);
        WifiScanResultGate.RequestDecision guest2 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 1_700L);
        check(guest1.decision == WifiScanResultGate.DECISION_COALESCE, "guest 1 coalesced");
        check(guest2.decision == WifiScanResultGate.DECISION_COALESCE, "guest 2 coalesced");
        check(gate.activeRequest().id == user.request.id, "only one active task");
        check(gate.onPlatformStartResult(user.request.id, true, 1_000L), "one platform start");

        int read = gate.beginRead();
        check(gate.acceptBroadcast(2_000L, true, true, 1_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "shared fresh result");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_FRESH, "user FRESH");
        check(tap2.request.completionStatus == WifiScanResultGate.RESULT_LOCAL_THROTTLED,
                "local throttle stays distinct");
        check(guest1.request.completionStatus == WifiScanResultGate.RESULT_FRESH
                && guest2.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "all coalesced requests completed");
        check(guest1.request.resultGeneration == 1 && guest2.request.resultGeneration == 1,
                "coalesced generation shared");
        check(gate.requestCount() == 4L, "all four requests recorded");
        check(gate.requestHistory().size() == 4, "request history retained");
        check(!gate.awaitingFresh(), "coalesced active task cleared");

        // Coalesced task that fails to start completes every attached request as failure.
        WifiScanResultGate gate2 = new WifiScanResultGate(0L, 5_000L, 30_000L, 10_000L);
        WifiScanResultGate.RequestDecision u2 = gate2.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 5_000L);
        check(u2.decision == WifiScanResultGate.DECISION_START, "gate2 user starts");
        WifiScanResultGate.RequestDecision c1 = gate2.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 5_100L);
        WifiScanResultGate.RequestDecision c2 = gate2.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 5_200L);
        check(c1.decision == WifiScanResultGate.DECISION_COALESCE, "gate2 guest 1 coalesced");
        check(c2.decision == WifiScanResultGate.DECISION_COALESCE, "gate2 guest 2 coalesced");
        check(!gate2.onPlatformStartResult(u2.request.id, false, 5_000L), "platform refused");
        check(!gate2.awaitingFresh(), "failure clears active task");
        check(u2.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED,
                "starter marked failed");
        check(c1.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED
                && c2.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED,
                "coalesced requests marked failed");
        check(gate2.currentGeneration() == 0 && !gate2.hasFreshResults(),
                "start failure publishes nothing");

        System.out.println("WifiScanCoalescingTest: ok (MOCK)");
    }
}
