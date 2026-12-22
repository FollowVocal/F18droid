// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline permission-policy test; no Android runtime or hardware is accessed.
package dev.idroid.panel;

public final class ConnectivityPermissionFlowTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        check(ConnectivityPermissionPolicy.permissionFor(
                ConnectivityPermissionPolicy.WIFI_SCAN, 32) == null, "API32 Wi-Fi scan unsupported");
        check(ConnectivityPermissionPolicy.NEARBY_WIFI_DEVICES.equals(
                ConnectivityPermissionPolicy.permissionFor(ConnectivityPermissionPolicy.WIFI_SCAN, 33)),
                "API33 uses NEARBY_WIFI_DEVICES");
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
                ConnectivityPermissionPolicy.WIFI_SCAN, 33, true, false, false);
        check(grant == ConnectivityPermissionPolicy.GRANTED, "granted stays granted");
        int ask = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_SCAN, 33, false, false, false);
        check(ask == ConnectivityPermissionPolicy.ASK, "first tap asks");
        int retry = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_SCAN, 33, false, true, true);
        check(retry == ConnectivityPermissionPolicy.ASK, "reason explained before retry");
        int settings = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.WIFI_SCAN, 33, false, true, false);
        check(settings == ConnectivityPermissionPolicy.OPEN_SETTINGS, "never loop popups");
        int unsupported = ConnectivityPermissionPolicy.decide(
                ConnectivityPermissionPolicy.PHONE_STATE, 30, false, false, false);
        check(unsupported == ConnectivityPermissionPolicy.UNSUPPORTED, "API<31 unsupported");

        for (String forbidden : ConnectivityPermissionPolicy.forbidden()) {
            for (String feature : ConnectivityPermissionPolicy.features()) {
                for (int sdk = 26; sdk <= 37; sdk++) {
                    String permission = ConnectivityPermissionPolicy.permissionFor(feature, sdk);
                    check(!forbidden.equals(permission), "forbidden permission requested: " + forbidden);
                }
            }
        }
        check(ConnectivityPermissionPolicy.permissionFor(
                ConnectivityPermissionPolicy.WIFI_SCAN, 33).equals("android.permission.NEARBY_WIFI_DEVICES"),
                "Wi-Fi scan uses Nearby devices");
        check(!ConnectivityPermissionPolicy.NEARBY_WIFI_DEVICES.contains("LOCATION"),
                "no location-derived permission");
        System.out.println("ConnectivityPermissionFlowTest: ok (MOCK)");
    }
}