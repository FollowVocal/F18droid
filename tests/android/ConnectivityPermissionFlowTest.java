// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline permission-policy test; no Android runtime or hardware is accessed.
package dev.idroid.panel;

public final class ConnectivityPermissionFlowTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // R117.1.2.1 two-tier Wi-Fi policy: base nearby (API 33+) vs scan-only FINE location.
        check(ConnectivityPermissionPolicy.permissionFor(
                ConnectivityPermissionPolicy.WIFI_NEARBY, 32) == null, "API32 has no NEARBY permission");
        check(ConnectivityPermissionPolicy.NEARBY_WIFI_DEVICES.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.WIFI_NEARBY, 33)),
                "API33+ nearby uses NEARBY_WIFI_DEVICES");
        check(ConnectivityPermissionPolicy.NEARBY_WIFI_DEVICES.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.WIFI_NEARBY, 37)),
                "API37 nearby uses NEARBY_WIFI_DEVICES");
        check(ConnectivityPermissionPolicy.ACCESS_FINE_LOCATION.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, 26)),
                "API26+ scan location uses ACCESS_FINE_LOCATION");
        check(ConnectivityPermissionPolicy.ACCESS_FINE_LOCATION.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, 33)),
                "API33 scan location still uses ACCESS_FINE_LOCATION");
        check(ConnectivityPermissionPolicy.ACCESS_FINE_LOCATION.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, 37)),
                "API37 scan location still uses ACCESS_FINE_LOCATION");

        check(ConnectivityPermissionPolicy.BT_SCAN.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.BLUETOOTH_SCAN, 31)),
                "API31 BT scan");
        check(ConnectivityPermissionPolicy.BT_CONNECT.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.BLUETOOTH_CONNECT, 31)),
                "API31 BT connect");
        check(ConnectivityPermissionPolicy.READ_PHONE_STATE.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.PHONE_STATE, 33)),
                "phone state");

        int grant = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, 33, true, false, false);
        check(grant == ConnectivityPermissionPolicy.GRANTED, "granted stays granted");
        int ask = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, 33, false, false, false);
        check(ask == ConnectivityPermissionPolicy.ASK, "first scan asks");
        int retry = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, 33, false, true, true);
        check(retry == ConnectivityPermissionPolicy.ASK, "reason explained before retry");
        int settings = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_SCAN_LOCATION, 33, false, true, false);
        check(settings == ConnectivityPermissionPolicy.OPEN_SETTINGS, "never loop popups");
        int unsupported = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.PHONE_STATE, 30, false, false, false);
        check(unsupported == ConnectivityPermissionPolicy.UNSUPPORTED, "API<31 unsupported");
        int nearbyUnsupported = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_NEARBY, 32, false, false, false);
        check(nearbyUnsupported == ConnectivityPermissionPolicy.UNSUPPORTED, "API<33 nearby unsupported");

        for (String forbidden : ConnectivityPermissionPolicy.forbidden()) {
            for (String feature : ConnectivityPermissionPolicy.features()) {
                for (int sdk = 26; sdk <= 37; sdk++) {
                    String permission = ConnectivityPermissionPolicy.permissionFor(feature, sdk);
                    check(!forbidden.equals(permission), "forbidden permission requested: " + forbidden);
                }
            }
        }
        check(!ConnectivityPermissionPolicy.NEARBY_WIFI_DEVICES.contains("LOCATION"),
                "nearby permission is not location-derived");
        check(ConnectivityPermissionPolicy.forbidden()[0].equals("android.permission.ACCESS_COARSE_LOCATION"),
                "COARSE location is never requested");
        System.out.println("ConnectivityPermissionFlowTest: ok (MOCK)");
    }
}