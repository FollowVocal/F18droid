// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline scan priority test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanPriorityTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 0L, 0L, 0L);

        // User foreground starts; guest background arriving during it coalesces instead
        // of launching a second Android startScan().
        WifiScanResultGate.RequestDecision user = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(user.decision == WifiScanResultGate.DECISION_START, "user starts");
        WifiScanResultGate.RequestDecision guest1 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 1_100L);
        WifiScanResultGate.RequestDecision guest2 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 1_200L);
        check(guest1.decision == WifiScanResultGate.DECISION_COALESCE, "guest 1 coalesces");
        check(guest2.decision == WifiScanResultGate.DECISION_COALESCE, "guest 2 coalesces");
        check(gate.activeRequest().id == user.request.id, "single active Android task");
        check(gate.onPlatformStartResult(user.request.id, true, 1_000L), "platform accepted once");
        int read = gate.beginRead();
        check(gate.acceptBroadcast(2_000L, true, true, 1_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "coalesced result fresh");
        check(user.request.completionStatus == WifiScanResultGate.RESULT_FRESH, "user got result");
        check(guest1.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "guest 1 got same result");
        check(guest2.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "guest 2 got same result");
        check(guest1.request.resultGeneration == 1 && guest2.request.resultGeneration == 1,
                "coalesced requests share generation");
        check(!gate.awaitingFresh(), "task complete");

        // Guest background starts after user result. It must not refresh user's cooldown.
        WifiScanResultGate.RequestDecision guest3 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 3_000L);
        check(guest3.decision == WifiScanResultGate.DECISION_START, "guest resumes after user");
        check(gate.onPlatformStartResult(guest3.request.id, true, 3_000L), "guest accepted");
        check(!gate.withinUserThrottle(11_001L),
                "guest dispatch at 3s does not move user 10s cooldown from 1s");

        // At 11.001s the user can join the active guest task instead of being throttled.
        WifiScanResultGate.RequestDecision user2 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 11_001L);
        check(user2.decision == WifiScanResultGate.DECISION_COALESCE,
                "user joins active guest task instead of local throttle");
        check(gate.withinUserThrottle(11_001L), "user cooldown now owned by user request");
        read = gate.beginRead();
        check(gate.acceptBroadcast(11_200L, true, true, 2_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "shared result fresh");
        check(user2.request.completionStatus == WifiScanResultGate.RESULT_FRESH,
                "coalesced user request completed");
        check(guest3.request.resultGeneration == 2 && user2.request.resultGeneration == 2,
                "shared generation 2 recorded");

        // While the user request is active, another guest request still coalesces.
        WifiScanResultGate.RequestDecision user3 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 21_001L);
        check(user3.decision == WifiScanResultGate.DECISION_START, "user starts new task");
        WifiScanResultGate.RequestDecision guest4 = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 21_100L);
        check(guest4.decision == WifiScanResultGate.DECISION_COALESCE,
                "guest coalesces onto user task");
        check(gate.activeRequest().id == user3.request.id, "user task remains the single active");

        System.out.println("WifiScanPriorityTest: ok (MOCK)");
    }
}
