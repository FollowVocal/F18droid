// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline permission-revocation test; no Android runtime or hardware.
package dev.idroid.panel;

public final class WifiScanPermissionRevocationTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // Granted state, then revoke each tier independently on API 37.
        check(WifiScanPolicy.evaluate(37, true, true, true) == WifiScanPolicy.READY,
                "start granted");
        check(WifiScanPolicy.evaluate(37, true, false, true)
                == WifiScanPolicy.NEED_FINE_LOCATION,
                "FINE revoked becomes NEED_FINE, not generic denial");
        check(WifiScanPolicy.evaluate(37, false, true, true)
                == WifiScanPolicy.NEED_NEARBY_WIFI,
                "NEARBY revoked becomes NEED_NEARBY");
        check(WifiScanPolicy.evaluate(37, false, false, true)
                == WifiScanPolicy.NEED_NEARBY_WIFI,
                "both revoked reports NEARBY first");
        check(WifiScanPolicy.missingPermissions(37, true, false).length == 1
                && WifiScanPolicy.ACCESS_FINE_LOCATION.equals(
                        WifiScanPolicy.missingPermissions(37, true, false)[0]),
                "revoked FINE is the only missing permission");
        check(WifiScanPolicy.missingPermissions(37, false, true).length == 1
                && WifiScanPolicy.NEARBY_WIFI_DEVICES.equals(
                        WifiScanPolicy.missingPermissions(37, false, true)[0]),
                "revoked NEARBY is the only missing permission");

        // On API 30-32 revoking FINE disables only scan, never the rest of connectivity.
        check(WifiScanPolicy.evaluate(32, false, false, true)
                == WifiScanPolicy.NEED_FINE_LOCATION,
                "API32 revoked FINE blocks only scanning");

        // Permanent denial routes to Settings and never loops prompts.
        check(WifiScanPolicy.decide(37, true, false, true, true, false)
                == WifiScanPolicy.DECIDE_OPEN_SETTINGS,
                "permanent FINE denial opens settings");
        check(WifiScanPolicy.decide(37, false, true, true, true, false)
                == WifiScanPolicy.DECIDE_OPEN_SETTINGS,
                "permanent NEARBY denial opens settings");
        check(WifiScanPolicy.decide(37, true, false, true, true, true)
                == WifiScanPolicy.DECIDE_ASK,
                "normal denial can explain rationale once");

        // Revocation cancels any in-flight scan wait; a stale cached table is not published.
        WifiScanResultGate gate = new WifiScanResultGate(10_000L);
        gate.noteBaseline(1000L);
        check(gate.beginRequest(100L), "scan request in flight");
        gate.cancelRequest();
        check(!gate.awaitingFresh(), "revocation cancels wait");
        check(gate.acceptBroadcast(200L, true, true, 1000L) == WifiScanResultGate.RESULT_CACHE,
                "stale table after revocation is cache, not fresh");


        // R117.1.2.2: revocation cancels active + coalesced requests, clears table state,
        // advances generation, rejects stale reads and resets the pre-revocation cooldown.
        WifiScanResultGate g = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);
        WifiScanResultGate.RequestDecision u1 = g.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(u1.decision == WifiScanResultGate.DECISION_START, "new gate user starts");
        check(g.onPlatformStartResult(u1.request.id, true, 1_000L), "new gate accepted");
        int read = g.beginRead();
        check(g.acceptBroadcast(1_100L, true, true, 1_000L, read)
                == WifiScanResultGate.RESULT_FRESH, "new gate fresh");
        check(g.acceptPublication(1), "new gate gen 1 published");
        WifiScanResultGate.RequestDecision u2 = g.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 12_000L);
        check(u2.decision == WifiScanResultGate.DECISION_START, "pending user request");
        WifiScanResultGate.RequestDecision bg = g.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 12_100L);
        check(bg.decision == WifiScanResultGate.DECISION_COALESCE, "pending guest coalesced");
        int oldGen = g.currentGeneration();
        int clearedGen = g.invalidateForPermission(12_500L);
        check(clearedGen == oldGen + 1, "revocation advances generation");
        check(!g.awaitingFresh(), "revocation cancels pending wait");
        check(u2.request.completionStatus == WifiScanResultGate.RESULT_CANCELLED
                && bg.request.completionStatus == WifiScanResultGate.RESULT_CANCELLED,
                "pending requests cancelled");
        check(!g.hasFreshResults() && g.freshAgeMs(12_600L) == -1L,
                "fresh cache invalidated");
        check(g.lastResultTimestampMs() == -1L, "timestamp baseline cleared");
        check(!g.acceptPublication(oldGen), "old generation cannot publish after clear");
        check(g.acceptPublication(clearedGen), "empty permission table generation accepted");
        check(g.acceptBroadcast(13_000L, true, true, 5_000L, oldGen)
                == WifiScanResultGate.RESULT_STALE_IGNORED, "pre-revocation read rejected");
        check(g.lastResultTimestampMs() == -1L, "stale read did not restore baseline");
        check(!g.withinUserThrottle(13_000L), "revocation resets cooldown for future grant");
        WifiScanResultGate.RequestDecision regrant = g.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 13_000L);
        check(regrant.decision == WifiScanResultGate.DECISION_START,
                "re-granted user can scan immediately");
        check(regrant.request.baselineTimestampMs == -1L,
                "new request baseline starts clean after revocation");

        System.out.println("WifiScanPermissionRevocationTest: ok (MOCK)");
    }
}