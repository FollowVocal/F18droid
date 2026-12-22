// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline permission/state policy and source-contract test; no runtime prompt is shown.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothPowerPermissionStateTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        check(!BluetoothPowerState.permissionGranted(false, true, true), "unsupported denied");
        check(!BluetoothPowerState.permissionGranted(true, false, true), "SCAN required");
        check(!BluetoothPowerState.permissionGranted(true, true, false), "CONNECT required");
        check(BluetoothPowerState.permissionGranted(true, true, true), "both required");
        check(BluetoothPowerState.powerStep(false, true, true, false) == BluetoothPowerState.STEP_PERMISSION,
                "permission first");
        check(BluetoothPowerState.powerStep(true, true, true, false) == BluetoothPowerState.STEP_ENABLE,
                "system enable request");
        check(BluetoothPowerState.powerStep(true, true, false, true) == BluetoothPowerState.STEP_AUTHORIZED,
                "adapter already on");
        check(BluetoothPowerState.powerStep(true, true, false, false) == BluetoothPowerState.STEP_OFF,
                "no usable adapter -> guest off");
        String src = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothPower.java")), StandardCharsets.UTF_8);
        check(src.contains("Manifest.permission.BLUETOOTH_SCAN"), "SCAN");
        check(src.contains("Manifest.permission.BLUETOOTH_CONNECT"), "CONNECT");
        check(src.contains("requestPermissions"), "permission request path");
        check(src.contains("permissionResult"), "permission result");
        check(src.contains("permissionChanged"), "permission revocation");
        check(!src.contains("ACCESS_FINE_LOCATION"), "no extra location permission");
        check(!src.contains("BLUETOOTH_ADVERTISE"), "no advertise permission");
        System.out.println("BluetoothPowerPermissionStateTest: ok (MOCK)");
    }
}
