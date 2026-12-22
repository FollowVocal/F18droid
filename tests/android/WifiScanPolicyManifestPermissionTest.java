// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline WifiScanPolicy manifest-permission test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiScanPolicyManifestPermissionTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        check(WifiScanPolicy.CHANGE_WIFI_STATE.equals(
                "android.permission.CHANGE_WIFI_STATE"), "CHANGE_WIFI_STATE constant");
        check(WifiScanPolicy.evaluate(37, true, true, true, true, true)
                == WifiScanPolicy.READY, "all permissions + service READY");
        check(WifiScanPolicy.evaluate(37, true, true, true, false, true)
                == WifiScanPolicy.CHANGE_WIFI_STATE_MISSING,
                "missing CHANGE_WIFI_STATE is never READY");
        check(WifiScanPolicy.evaluate(37, true, true, true, false, true)
                != WifiScanPolicy.READY, "manifest missing cannot be promoted");
        // Legacy 4-arg overload keeps old policy tests stable.
        check(WifiScanPolicy.evaluate(37, true, true, true) == WifiScanPolicy.READY,
                "legacy 4-arg READY remains compatible");

        // CHANGE_WIFI_STATE is an install permission, not a runtime request.
        for (int sdk = 26; sdk <= 37; sdk++) {
            for (String p : WifiScanPolicy.requiredPermissions(sdk)) {
                check(!WifiScanPolicy.CHANGE_WIFI_STATE.equals(p),
                        "requiredPermissions is runtime-only");
            }
            check(!java.util.Arrays.asList(
                    WifiScanPolicy.missingPermissions(sdk, true, true))
                    .contains(WifiScanPolicy.CHANGE_WIFI_STATE),
                    "missingPermissions never asks for CHANGE_WIFI_STATE");
        }
        System.out.println("WifiScanPolicyManifestPermissionTest: ok (MOCK)");
    }
}