// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure policy for the user-initiated connectivity permission flows (R117.1.1, updated
 * by R117.1.2.1 and R117.1.2.3).
 *
 * Rules:
 *  - base Wi-Fi state and scanning use separate permission tiers:
 *      * nearby Wi-Fi devices (API 33+): base nearby Wi-Fi access, neverForLocation;
 *      * ACCESS_FINE_LOCATION: optional, only for WifiManager.startScan()/getScanResults();
 *  - CHANGE_WIFI_STATE is a normal install permission allowed in the Manifest only to
 *    satisfy Android's WifiManager.startScan() permission check. It is never requested
 *    at runtime and does not enable Wi-Fi toggling or configuration changes;
 *  - never asks for COARSE location, BLUETOOTH_ADVERTISE, Shizuku or background location;
 *  - a permanently denied permission routes to Settings instead of re-prompting.
 */
final class ConnectivityPermissionPolicy {
    static final String WIFI_NEARBY = "wifi_nearby";
    static final String WIFI_SCAN_LOCATION = "wifi_scan_location";
    static final String BLUETOOTH_SCAN = "bluetooth_scan";
    static final String BLUETOOTH_CONNECT = "bluetooth_connect";
    static final String PHONE_STATE = "phone_state";

    static final String NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES";
    static final String ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION";
    /** Normal install permission declared for startScan(); never runtime-requested. */
    static final String CHANGE_WIFI_STATE = "android.permission.CHANGE_WIFI_STATE";
    static final String BT_SCAN = "android.permission.BLUETOOTH_SCAN";
    static final String BT_CONNECT = "android.permission.BLUETOOTH_CONNECT";
    static final String READ_PHONE_STATE = "android.permission.READ_PHONE_STATE";

    static final int GRANTED = 0;
    static final int ASK = 1;
    static final int OPEN_SETTINGS = 2;
    static final int UNSUPPORTED = 3;

    private ConnectivityPermissionPolicy() { }

    static String[] features() {
        return new String[] {
            WIFI_NEARBY, WIFI_SCAN_LOCATION, BLUETOOTH_SCAN, BLUETOOTH_CONNECT, PHONE_STATE
        };
    }

    /** Runtime permission Android will prompt for, or null when unsupported on this API. */
    static String permissionFor(String feature, int sdk) {
        if (WIFI_NEARBY.equals(feature)) return sdk >= 33 ? NEARBY_WIFI_DEVICES : null;
        if (WIFI_SCAN_LOCATION.equals(feature)) return sdk >= 26 ? ACCESS_FINE_LOCATION : null;
        if (BLUETOOTH_SCAN.equals(feature)) return sdk >= 31 ? BT_SCAN : null;
        if (BLUETOOTH_CONNECT.equals(feature)) return sdk >= 31 ? BT_CONNECT : null;
        if (PHONE_STATE.equals(feature)) return sdk >= 31 ? READ_PHONE_STATE : null;
        return null;
    }

    /** Permission is only requested after an explicit user action on the row/button. */
    static int decide(String feature, int sdk, boolean granted,
                      boolean requestedBefore, boolean canShowRationale) {
        if (permissionFor(feature, sdk) == null) return UNSUPPORTED;
        if (granted) return GRANTED;
        if (requestedBefore && !canShowRationale) return OPEN_SETTINGS;
        return ASK;
    }

    /** Permissions this feature family must never request or declare. */
    static String[] forbidden() {
        return new String[] {
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.BLUETOOTH_ADVERTISE",
            "moe.shizuku.manager.permission",
        };
    }
}