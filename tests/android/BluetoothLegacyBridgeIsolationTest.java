// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline legacy Bridge isolation source-contract test; no Bluetooth API is called.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothLegacyBridgeIsolationTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        String bridge = read("app/src/dev/idroid/panel/BluetoothHostBridge.java");
        check(bridge.contains("LEGACY / TRANSITION"), "legacy marker");
        check(bridge.contains("LEGACY_TRANSITION_READ_ONLY"), "read-only marker");
        check(bridge.contains("legacy_read_only"), "blocked error");
        int scan = bridge.indexOf("static boolean startScan(");
        int scanOld = bridge.indexOf("/* historical implementation", scan);
        check(scan > 0 && scanOld > scan && bridge.substring(scan, scanOld).contains("return false;"),
                "startScan blocked");
        int pair = bridge.indexOf("static boolean pair(");
        int pairOld = bridge.indexOf("/* historical implementation", pair);
        check(pair > 0 && pairOld > pair && bridge.substring(pair, pairOld).contains("return false;"),
                "pair blocked");
        int gatt = bridge.indexOf("static BluetoothGattClient connectGatt(");
        int gattOld = bridge.indexOf("/* historical implementation", gatt);
        check(gatt > 0 && gattOld > gatt && bridge.substring(gatt, gattOld).contains("return null;"),
                "connectGatt blocked");
        check(bridge.contains("refreshSnapshot") && bridge.contains("pairedDevices"), "read-only UI kept");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(!link.contains("BluetoothHostBridge") && !link.contains("BluetoothGattClient"),
                "new link independent");
        check(!power.contains("BluetoothHostBridge") && !power.contains("BluetoothGattClient"),
                "new power independent");
        String activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java");
        check(!activity.contains("BluetoothHostBridge.startScan(") && !activity.contains("BluetoothHostBridge.pair(")
                && !activity.contains("BluetoothHostBridge.connectGatt("),
                "UI does not start new physical operations");
        System.out.println("BluetoothLegacyBridgeIsolationTest: ok (MOCK)");
    }
}
