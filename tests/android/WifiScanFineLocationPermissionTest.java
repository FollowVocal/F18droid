// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline Wi-Fi scan permission matrix test; no Android runtime or hardware.
package dev.idroid.panel;

public final class WifiScanFineLocationPermissionTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static boolean contains(String[] values, String needle) {
        for (String v : values) if (needle.equals(v)) return true;
        return false;
    }

    public static void main(String[] args) {
        // API 37 / Android 17: NEARBY + FINE are both required for scans.
        check(WifiScanPolicy.requiresFineLocation(37), "API37 still requires FINE location");
        check(WifiScanPolicy.requiresNearbyWifi(37), "API37 requires NEARBY");
        check(WifiScanPolicy.evaluate(37, true, false, true)
                == WifiScanPolicy.NEED_FINE_LOCATION,
                "API37 NEARBY alone is not enough to scan");
        check(WifiScanPolicy.evaluate(37, false, true, true)
                == WifiScanPolicy.NEED_NEARBY_WIFI,
                "API37 FINE alone still needs NEARBY");
        check(WifiScanPolicy.evaluate(37, true, true, true) == WifiScanPolicy.READY,
                "API37 both permissions ready");
        String[] p37 = WifiScanPolicy.requiredPermissions(37);
        check(p37.length == 2 && contains(p37, WifiScanPolicy.NEARBY_WIFI_DEVICES)
                && contains(p37, WifiScanPolicy.ACCESS_FINE_LOCATION),
                "API37 permission matrix has NEARBY + FINE");

        // API 33-36: same two-permission requirement for scanning.
        for (int sdk = 33; sdk <= 36; sdk++) {
            check(WifiScanPolicy.evaluate(sdk, true, false, true)
                    == WifiScanPolicy.NEED_FINE_LOCATION, "API" + sdk + " requires FINE");
            check(WifiScanPolicy.evaluate(sdk, true, true, true) == WifiScanPolicy.READY,
                    "API" + sdk + " both ready");
            String[] missing = WifiScanPolicy.missingPermissions(sdk, true, false);
            check(missing.length == 1
                    && WifiScanPolicy.ACCESS_FINE_LOCATION.equals(missing[0]),
                    "API" + sdk + " missing list is FINE only");
        }

        // API 31-32: FINE only; NEARBY does not exist for these versions.
        for (int sdk = 31; sdk <= 32; sdk++) {
            check(!WifiScanPolicy.requiresNearbyWifi(sdk), "API" + sdk + " does not need NEARBY");
            check(WifiScanPolicy.requiresFineLocation(sdk), "API" + sdk + " needs FINE");
            String[] p = WifiScanPolicy.requiredPermissions(sdk);
            check(p.length == 1 && WifiScanPolicy.ACCESS_FINE_LOCATION.equals(p[0]),
                    "API" + sdk + " matrix is FINE only");
            check(WifiScanPolicy.evaluate(sdk, false, true, true) == WifiScanPolicy.READY,
                    "API" + sdk + " FINE grants scan even if nearby flag false");
            check(WifiScanPolicy.evaluate(sdk, false, false, true)
                    == WifiScanPolicy.NEED_FINE_LOCATION,
                    "API" + sdk + " missing FINE reported");
        }

        // API 30 and below (supported floor is API 26): FINE only; API < 26 unsupported.
        for (int sdk = 26; sdk <= 30; sdk++) {
            String[] p = WifiScanPolicy.requiredPermissions(sdk);
            check(p.length == 1 && WifiScanPolicy.ACCESS_FINE_LOCATION.equals(p[0]),
                    "API" + sdk + " matrix is FINE only");
            check(WifiScanPolicy.evaluate(sdk, false, false, true)
                    == WifiScanPolicy.NEED_FINE_LOCATION,
                    "API" + sdk + " missing FINE reported");
        }
        check(WifiScanPolicy.evaluate(25, true, true, true) == WifiScanPolicy.UNSUPPORTED,
                "API25 unsupported");
        check(WifiScanPolicy.missingPermissions(25, false, false).length == 0,
                "API25 has no runtime permissions");
        check(WifiScanPolicy.decide(25, true, true, true, false, false)
                == WifiScanPolicy.DECIDE_UNSUPPORTED,
                "API25 tap reports unsupported");

        System.out.println("WifiScanFineLocationPermissionTest: ok (MOCK)");
    }
}