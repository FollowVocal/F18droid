// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline system location-services switch test; no Android runtime or hardware.
package dev.idroid.panel;

public final class WifiScanServiceEnabledTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // Granted permissions + location services off must be distinct from "not granted".
        check(WifiScanPolicy.evaluate(37, true, true, false)
                == WifiScanPolicy.LOCATION_SERVICES_OFF,
                "API37 both granted but service off");
        check(WifiScanPolicy.evaluate(33, true, true, false)
                == WifiScanPolicy.LOCATION_SERVICES_OFF,
                "API33 both granted but service off");
        check(WifiScanPolicy.evaluate(30, false, true, false)
                == WifiScanPolicy.LOCATION_SERVICES_OFF,
                "API30 FINE granted but service off");
        check(WifiScanPolicy.evaluate(37, true, true, false)
                != WifiScanPolicy.NEED_FINE_LOCATION,
                "service off is not reported as missing permission");
        check(WifiScanPolicy.decide(37, true, true, false, true, true)
                == WifiScanPolicy.DECIDE_LOCATION_OFF,
                "service off route opens location guidance");
        check(WifiScanPolicy.decide(37, true, true, false, false, false)
                == WifiScanPolicy.DECIDE_LOCATION_OFF,
                "service off is independent of rationale state");

        // Missing permission takes priority; never claim service-off when permission absent.
        check(WifiScanPolicy.evaluate(37, true, false, false)
                == WifiScanPolicy.NEED_FINE_LOCATION,
                "missing FINE wins over service off");
        check(WifiScanPolicy.evaluate(37, false, true, false)
                == WifiScanPolicy.NEED_NEARBY_WIFI,
                "missing NEARBY wins over service off");

        // Service re-enabled with both permissions becomes READY without new permission prompt.
        check(WifiScanPolicy.decide(37, true, true, true, true, false)
                == WifiScanPolicy.DECIDE_SCAN,
                "service re-enabled scans with existing grants");

        System.out.println("WifiScanServiceEnabledTest: ok (MOCK)");
    }
}