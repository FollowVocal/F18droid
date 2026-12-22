// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure policy for user-initiated Wi-Fi scanning (R117.1.2.1).
 *
 * Android's Wi-Fi permission model (https://developer.android.com/develop/connectivity/wifi/wifi-permissions)
 * requires ACCESS_FINE_LOCATION for WifiManager.startScan() and getScanResults(), even
 * when the app targets Android 13+. NEARBY_WIFI_DEVICES (API 33+) cannot replace the
 * location permission for those two APIs. Basic Wi-Fi state does not use this path and
 * never asks for location.
 *
 * No Android imports: offline tests exercise every SDK/permission/service combination.
 */
final class WifiScanPolicy {
    static final String NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES";
    static final String ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION";

    // Evaluation results.
    static final int READY = 0;
    static final int NEED_NEARBY_WIFI = 1;
    static final int NEED_FINE_LOCATION = 2;
    static final int LOCATION_SERVICES_OFF = 3;
    static final int UNSUPPORTED = 4;

    // Request-flow decisions.
    static final int DECIDE_SCAN = 0;
    static final int DECIDE_ASK = 1;
    static final int DECIDE_OPEN_SETTINGS = 2;
    static final int DECIDE_LOCATION_OFF = 3;
    static final int DECIDE_UNSUPPORTED = 4;

    private WifiScanPolicy() { }

    static boolean supported(int sdk) {
        return sdk >= 26;
    }

    /** NEARBY_WIFI_DEVICES exists from Android 13 (API 33). */
    static boolean requiresNearbyWifi(int sdk) {
        return sdk >= 33;
    }

    /** startScan()/getScanResults() require ACCESS_FINE_LOCATION on every supported API. */
    static boolean requiresFineLocation(int sdk) {
        return sdk >= 26;
    }

    static String[] requiredPermissions(int sdk) {
        if (!supported(sdk)) return new String[0];
        if (requiresNearbyWifi(sdk)) {
            return new String[] { NEARBY_WIFI_DEVICES, ACCESS_FINE_LOCATION };
        }
        return new String[] { ACCESS_FINE_LOCATION };
    }

    static String[] missingPermissions(int sdk, boolean nearbyGranted, boolean fineGranted) {
        if (!supported(sdk)) return new String[0];
        boolean needNearby = requiresNearbyWifi(sdk) && !nearbyGranted;
        boolean needFine = requiresFineLocation(sdk) && !fineGranted;
        if (needNearby && needFine) {
            return new String[] { NEARBY_WIFI_DEVICES, ACCESS_FINE_LOCATION };
        }
        if (needNearby) return new String[] { NEARBY_WIFI_DEVICES };
        if (needFine) return new String[] { ACCESS_FINE_LOCATION };
        return new String[0];
    }

    /**
     * Full scan readiness: platform support, both permission tiers, and the system
     * location-services switch. A granted permission with location services off is
     * reported as LOCATION_SERVICES_OFF, never as a generic denial.
     */
    static int evaluate(int sdk, boolean nearbyGranted, boolean fineGranted,
                        boolean locationServicesEnabled) {
        if (!supported(sdk)) return UNSUPPORTED;
        if (requiresNearbyWifi(sdk) && !nearbyGranted) return NEED_NEARBY_WIFI;
        if (requiresFineLocation(sdk) && !fineGranted) return NEED_FINE_LOCATION;
        if (!locationServicesEnabled) return LOCATION_SERVICES_OFF;
        return READY;
    }

    /**
     * Decides what a user tap should do. It never loops runtime prompts: once a missing
     * permission was requested before and Android no longer allows a rationale, the
     * user is sent to app settings instead.
     */
    static int decide(int sdk, boolean nearbyGranted, boolean fineGranted,
                      boolean locationServicesEnabled, boolean requestedBefore,
                      boolean canShowRationale) {
        int state = evaluate(sdk, nearbyGranted, fineGranted, locationServicesEnabled);
        if (state == READY) return DECIDE_SCAN;
        if (state == UNSUPPORTED) return DECIDE_UNSUPPORTED;
        if (state == LOCATION_SERVICES_OFF) return DECIDE_LOCATION_OFF;
        if (requestedBefore && !canShowRationale) return DECIDE_OPEN_SETTINGS;
        return DECIDE_ASK;
    }
}