// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline installer quick-action source-contract test; installer is not run.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothInstallerQuickActionBTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        String m = new String(Files.readAllBytes(
                Paths.get("guest/installer/idroid-installd.m")), StandardCharsets.UTF_8);
        int b = m.indexOf("if (command == 'B') { turnOffGuestBluetooth(); return; }");
        int d = m.indexOf("if (command == 'D') { checkNetwork(); return; }");
        check(b > 0, "B action exists");
        check(d > b, "B precedes D");
        check(m.indexOf("if (command == 'B')") == m.lastIndexOf("if (command == 'B')"),
                "single B dispatch");
        for (String other : new String[]{"if (command == 'C' || command == 'N')", "if (command=='E')",
                "command=='W'", "command=='L'", "command=='A'", "checkNetwork();"}) {
            check(m.contains(other), "other action retained: " + other);
        }
        check(!m.contains("SetupDone") && !m.contains("PurpleBuddy") && !m.contains("mobileactivationd"),
                "B helper does not alter activation/identity");
        String power = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothPower.java")), StandardCharsets.UTF_8);
        check(power.contains("(byte)'B'"), "Host sends B");
        check(!power.contains("(byte)'D'") && !power.contains("(byte)'C'"), "no other quick actions");
        System.out.println("BluetoothInstallerQuickActionBTest: ok (MOCK)");
    }
}
