// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline manifest/permission-policy contract test; no Android runtime or radio.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class WifiChangeStateManifestTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        String manifest = read("app/AndroidManifest.xml");
        check(manifest.contains("android.permission.CHANGE_WIFI_STATE\""),
                "Manifest must declare CHANGE_WIFI_STATE");
        check(manifest.contains("android.permission.ACCESS_FINE_LOCATION\""),
                "Manifest must declare ACCESS_FINE_LOCATION");
        check(manifest.contains("android.permission.NEARBY_WIFI_DEVICES\""),
                "Manifest must declare NEARBY_WIFI_DEVICES");
        check(manifest.contains("android:usesPermissionFlags=\"neverForLocation\""),
                "NEARBY_WIFI_DEVICES keeps neverForLocation");
        check(!manifest.contains("android.permission.ACCESS_BACKGROUND_LOCATION"),
                "BACKGROUND_LOCATION stays absent");
        check(!manifest.contains("android.permission.ACCESS_COARSE_LOCATION"),
                "COARSE_LOCATION stays absent");
        check(!manifest.contains("android.permission.BLUETOOTH_ADVERTISE"),
                "BLUETOOTH_ADVERTISE stays absent");
        check(!manifest.contains("moe.shizuku.manager.permission"),
                "Shizuku permission stays absent");
        check(!manifest.contains("requestPermissions"),
                "Manifest never triggers runtime permission prompts");

        // Runtime permission policy must not ask for CHANGE_WIFI_STATE.
        for (String feature : ConnectivityPermissionPolicy.features()) {
            for (int sdk = 26; sdk <= 37; sdk++) {
                String permission = ConnectivityPermissionPolicy.permissionFor(feature, sdk);
                check(!ConnectivityPermissionPolicy.CHANGE_WIFI_STATE.equals(permission),
                        "CHANGE_WIFI_STATE is not a runtime-requestable feature");
            }
        }
        for (String forbidden : ConnectivityPermissionPolicy.forbidden()) {
            check(!ConnectivityPermissionPolicy.CHANGE_WIFI_STATE.equals(forbidden),
                    "CHANGE_WIFI_STATE is no longer forbidden");
        }
        check(ConnectivityPermissionPolicy.forbidden()[0].equals(
                "android.permission.ACCESS_COARSE_LOCATION"),
                "COARSE remains the first forbidden permission");
        System.out.println("WifiChangeStateManifestTest: ok (MOCK)");
    }
}