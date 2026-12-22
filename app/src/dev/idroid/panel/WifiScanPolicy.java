// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure policy for user-initiated Wi-Fi scanning (R117.1.2.1).
 *
 * Android's Wi-Fi permission model (https://developer.android.com/develop/connectivity/wifi/wifi-permissions)
 * requires ACCESS_FINE_LOCATION for WifiManager.startScan() and getScanResults(), even
 * when the app targets Android 13+. NEARBY_WIFI_DEVICES (API 33+) cannot replace the
 * location permission for those two APIs. WifiManager.startScan() also requires the
 * normal install permission CHANGE_WIFI_STATE; without it the platform throws
 * SecurityException even when location is granted (R117.1.2.3). Basic Wi-Fi state does
 * not use this path and never asks for location.
 *
 * No Android imports: offline tests exercise every SDK/permission/service combination.
 */
final class WifiScanPolicy {
    static final String NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES";
    static final String ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION";
    static final String CHANGE_WIFI_STATE = "android.permission.CHANGE_WIFI_STATE";

    // Evaluation results (R117.1.2.3 adds explicit permission/config/service states).
    static final int READY = 0;
    static final int NEARBY_WIFI_REQUIRED = 1;
    static final int FINE_LOCATION_REQUIRED = 2;
    static final int LOCATION_SERVICES_OFF = 3;
    static final int UNSUPPORTED = 4;
    static final int CHANGE_WIFI_STATE_MISSING = 5;
    static final int WIFI_SERVICE_UNAVAILABLE = 6;
    static final int PERMISSION_REVOKED = 7;

    // Backward-compatible R117.1.2.1 names used by existing policy tests/callers.
    static final int NEED_NEARBY_WIFI = NEARBY_WIFI_REQUIRED;
    static final int NEED_FINE_LOCATION = FINE_LOCATION_REQUIRED;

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
     *
     * Legacy overload: assumes CHANGE_WIFI_STATE is declared/granted and WifiManager is
     * available. Production code uses the full overload via WifiLink.scanState().
     */
    static int evaluate(int sdk, boolean nearbyGranted, boolean fineGranted,
                        boolean locationServicesEnabled) {
        return evaluate(sdk, nearbyGranted, fineGranted, locationServicesEnabled, true, true, false);
    }

    /**
     * R117.1.2.3 full readiness check. CHANGE_WIFI_STATE is a normal install permission
     * that must be declared and granted by PackageManager; it is never a runtime prompt.
     * A missing declaration is a configuration error and is reported before scan start.
     */
    static int evaluate(int sdk, boolean nearbyGranted, boolean fineGranted,
                        boolean locationServicesEnabled, boolean changeWifiGranted,
                        boolean wifiServiceAvailable) {
        return evaluate(sdk, nearbyGranted, fineGranted, locationServicesEnabled,
                changeWifiGranted, wifiServiceAvailable, false);
    }

    /**
     * Same as the full overload, with an explicit "was previously READY" flag so a
     * runtime revocation is distinguishable from a first-time missing permission.
     * Configuration and platform errors keep priority over runtime revocation.
     */
    static int evaluate(int sdk, boolean nearbyGranted, boolean fineGranted,
                        boolean locationServicesEnabled, boolean changeWifiGranted,
                        boolean wifiServiceAvailable, boolean previouslyReady) {
        if (!supported(sdk)) return UNSUPPORTED;
        if (!changeWifiGranted) return CHANGE_WIFI_STATE_MISSING;
        boolean missingNearby = requiresNearbyWifi(sdk) && !nearbyGranted;
        boolean missingFine = requiresFineLocation(sdk) && !fineGranted;
        if (missingNearby || missingFine) {
            if (previouslyReady) return PERMISSION_REVOKED;
            return missingNearby ? NEARBY_WIFI_REQUIRED : FINE_LOCATION_REQUIRED;
        }
        if (!locationServicesEnabled) return LOCATION_SERVICES_OFF;
        if (!wifiServiceAvailable) return WIFI_SERVICE_UNAVAILABLE;
        return READY;
    }

    static String stateName(int state) {
        switch (state) {
            case READY: return "READY";
            case NEARBY_WIFI_REQUIRED: return "NEARBY_WIFI_REQUIRED";
            case FINE_LOCATION_REQUIRED: return "FINE_LOCATION_REQUIRED";
            case LOCATION_SERVICES_OFF: return "LOCATION_SERVICES_OFF";
            case UNSUPPORTED: return "UNSUPPORTED";
            case CHANGE_WIFI_STATE_MISSING: return "CHANGE_WIFI_STATE_MISSING";
            case WIFI_SERVICE_UNAVAILABLE: return "WIFI_SERVICE_UNAVAILABLE";
            case PERMISSION_REVOKED: return "PERMISSION_REVOKED";
            default: return "UNKNOWN";
        }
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