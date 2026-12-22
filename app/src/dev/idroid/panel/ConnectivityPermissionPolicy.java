// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure policy for the user-initiated connectivity permission flow (R117.1.1).
 * No Android imports: offline tests exercise every SDK/denial combination.
 *
 * Rules:
 *  - never asks for location, BLUETOOTH_ADVERTISE or CHANGE_WIFI_STATE;
 *  - API levels where a permission would imply location are reported UNSUPPORTED;
 *  - a permanently denied permission routes to Settings instead of re-prompting.
 */
final class ConnectivityPermissionPolicy {
    static final String WIFI_SCAN = "wifi_scan";
    static final String BLUETOOTH_SCAN = "bluetooth_scan";
    static final String BLUETOOTH_CONNECT = "bluetooth_connect";
    static final String PHONE_STATE = "phone_state";

    static final String NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES";
    static final String BT_SCAN = "android.permission.BLUETOOTH_SCAN";
    static final String BT_CONNECT = "android.permission.BLUETOOTH_CONNECT";
    static final String READ_PHONE_STATE = "android.permission.READ_PHONE_STATE";

    static final int GRANTED = 0;
    static final int ASK = 1;
    static final int OPEN_SETTINGS = 2;
    static final int UNSUPPORTED = 3;

    private ConnectivityPermissionPolicy() { }

    static String[] features() {
        return new String[] { WIFI_SCAN, BLUETOOTH_SCAN, BLUETOOTH_CONNECT, PHONE_STATE };
    }

    /** Runtime permission Android will prompt for, or null when unsupported on this API. */
    static String permissionFor(String feature, int sdk) {
        if (WIFI_SCAN.equals(feature)) return sdk >= 33 ? NEARBY_WIFI_DEVICES : null;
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

    /** Permissions this feature family must never request. */
    static String[] forbidden() {
        return new String[] {
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.BLUETOOTH_ADVERTISE",
            "android.permission.CHANGE_WIFI_STATE",
        };
    }
}