// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline WifiScanPolicy state-mapping test; no Android runtime or radio.
package dev.idroid.panel;

public final class WifiPermissionStateMappingTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // Every required R117.1.2.3 state is distinct and named.
        check(WifiScanPolicy.READY == 0, "READY value");
        check(WifiScanPolicy.NEARBY_WIFI_REQUIRED == 1, "NEARBY value");
        check(WifiScanPolicy.FINE_LOCATION_REQUIRED == 2, "FINE value");
        check(WifiScanPolicy.LOCATION_SERVICES_OFF == 3, "LOCATION_OFF value");
        check(WifiScanPolicy.UNSUPPORTED == 4, "UNSUPPORTED value");
        check(WifiScanPolicy.CHANGE_WIFI_STATE_MISSING == 5, "CHANGE_WIFI_STATE missing value");
        check(WifiScanPolicy.WIFI_SERVICE_UNAVAILABLE == 6, "WIFI_SERVICE unavailable value");
        check(WifiScanPolicy.PERMISSION_REVOKED == 7, "PERMISSION_REVOKED value");
        check(WifiScanPolicy.NEED_NEARBY_WIFI == WifiScanPolicy.NEARBY_WIFI_REQUIRED,
                "legacy NEED_NEARBY alias");
        check(WifiScanPolicy.NEED_FINE_LOCATION == WifiScanPolicy.FINE_LOCATION_REQUIRED,
                "legacy NEED_FINE alias");

        check(WifiScanPolicy.evaluate(25, true, true, true, true, true)
                == WifiScanPolicy.UNSUPPORTED, "unsupported SDK");
        check(WifiScanPolicy.evaluate(37, false, true, true, true, true)
                == WifiScanPolicy.NEARBY_WIFI_REQUIRED, "nearby required");
        check(WifiScanPolicy.evaluate(37, true, false, true, true, true)
                == WifiScanPolicy.FINE_LOCATION_REQUIRED, "fine required");
        check(WifiScanPolicy.evaluate(37, true, true, false, true, true)
                == WifiScanPolicy.LOCATION_SERVICES_OFF, "location off");
        check(WifiScanPolicy.evaluate(37, true, true, true, false, true)
                == WifiScanPolicy.CHANGE_WIFI_STATE_MISSING, "manifest permission missing");
        check(WifiScanPolicy.evaluate(37, true, true, true, true, false)
                == WifiScanPolicy.WIFI_SERVICE_UNAVAILABLE, "wifi service unavailable");
        check(WifiScanPolicy.evaluate(37, true, true, true, true, true)
                == WifiScanPolicy.READY, "ready");

        // Once READY, a later runtime revocation maps to PERMISSION_REVOKED, while a
        // missing manifest declaration remains a configuration error.
        check(WifiScanPolicy.evaluate(37, false, true, true, true, true, true)
                == WifiScanPolicy.PERMISSION_REVOKED, "nearby revoked");
        check(WifiScanPolicy.evaluate(37, true, false, true, true, true, true)
                == WifiScanPolicy.PERMISSION_REVOKED, "fine revoked");
        check(WifiScanPolicy.evaluate(37, true, true, true, false, true, true)
                == WifiScanPolicy.CHANGE_WIFI_STATE_MISSING,
                "manifest missing keeps priority over revocation");
        check(WifiScanPolicy.evaluate(37, true, true, false, true, true, true)
                == WifiScanPolicy.LOCATION_SERVICES_OFF, "service off not revocation");

        check("READY".equals(WifiScanPolicy.stateName(WifiScanPolicy.READY)), "READY name");
        check("FINE_LOCATION_REQUIRED".equals(
                WifiScanPolicy.stateName(WifiScanPolicy.FINE_LOCATION_REQUIRED)), "FINE name");
        check("NEARBY_WIFI_REQUIRED".equals(
                WifiScanPolicy.stateName(WifiScanPolicy.NEARBY_WIFI_REQUIRED)), "NEARBY name");
        check("LOCATION_SERVICES_OFF".equals(
                WifiScanPolicy.stateName(WifiScanPolicy.LOCATION_SERVICES_OFF)), "location off name");
        check("CHANGE_WIFI_STATE_MISSING".equals(
                WifiScanPolicy.stateName(WifiScanPolicy.CHANGE_WIFI_STATE_MISSING)),
                "change wifi missing name");
        check("WIFI_SERVICE_UNAVAILABLE".equals(
                WifiScanPolicy.stateName(WifiScanPolicy.WIFI_SERVICE_UNAVAILABLE)),
                "service unavailable name");
        check("PERMISSION_REVOKED".equals(
                WifiScanPolicy.stateName(WifiScanPolicy.PERMISSION_REVOKED)), "revoked name");

        System.out.println("WifiPermissionStateMappingTest: ok (MOCK)");
    }
}