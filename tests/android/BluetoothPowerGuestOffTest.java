// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline Guest-off contract test; no BluetoothManager or Android adapter is touched.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothPowerGuestOffTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        BluetoothPowerState s = new BluetoothPowerState();
        s.noteGuestOff();
        s.noteGuestOff();
        check(s.guestOffCount() == 2, "guest off counted");
        check(!s.androidDisableRequested(), "Android disable never requested");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.contains("Installer.quickAction(activity, (byte)'B')"), "Guest-only B action");
        check(power.contains("link.accessResult(false)"), "pending access denied");
        check(!power.contains(".disable("), "no Android disable");
        String installer = read("guest/installer/idroid-installd.m");
        check(installer.contains("sysctlbyname(\"kern.idroid.bluetooth\""), "kernel H4 gate checked");
        check(installer.contains("[manager setPowered:NO]"), "Guest manager OFF only");
        check(installer.contains("BluetoothManager.framework/BluetoothManager"), "stock Guest manager");
        check(!installer.contains("setPowered:YES"), "never turns Guest on");
        check(installer.contains("if (command == 'B') { turnOffGuestBluetooth(); return; }"), "B action");
        String ent = read("guest/installer/entitlements.plist");
        check(ent.contains("com.apple.bluetooth.system"), "BluetoothManager entitlement");
        String java = read("app/src/dev/idroid/panel/Installer.java");
        check(java.contains("quick-actions.fifo"), "installer FIFO");
        System.out.println("BluetoothPowerGuestOffTest: ok (MOCK)");
    }
}
