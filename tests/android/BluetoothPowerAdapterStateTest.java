// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline adapter-state transition and source-contract test.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothPowerAdapterStateTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        BluetoothPowerState s = new BluetoothPowerState();
        s.beginPowerOn(7);
        s.setPending(BluetoothPowerState.PERMISSION);
        check(!s.finish(BluetoothPowerState.PERMISSION, 8, true, false, false),
                "stale generation rejected");
        check(s.pending() == BluetoothPowerState.NONE, "stale pending cleared");
        s.beginPowerOn(7);
        s.setPending(BluetoothPowerState.PERMISSION);
        check(!s.finish(BluetoothPowerState.PERMISSION, 7, true, true, false),
                "finishing activity rejected");
        s.setPending(BluetoothPowerState.PERMISSION);
        check(s.finish(BluetoothPowerState.PERMISSION, 7, true, false, false),
                "current generation accepted");
        String src = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothPower.java")), StandardCharsets.UTF_8);
        check(src.contains("ACTION_STATE_CHANGED"), "adapter broadcast");
        check(src.contains("Context.RECEIVER_EXPORTED"), "API 33 receiver flag");
        check(src.contains("ACTION_REQUEST_ENABLE"), "system enable only");
        check(src.contains("adapter.getState() == BluetoothAdapter.STATE_OFF"), "OFF state");
        check(src.contains("adapter.isEnabled()"), "ON state");
        check(!src.contains(".disable("), "never disables Android Bluetooth");
        check(!src.contains("ACTION_REQUEST_DISABLE"), "no disable intent");
        System.out.println("BluetoothPowerAdapterStateTest: ok (MOCK)");
    }
}
