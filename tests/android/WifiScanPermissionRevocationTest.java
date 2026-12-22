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

        System.out.println("WifiScanPermissionRevocationTest: ok (MOCK)");
    }
}