// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline Kernel argument source-contract test; kernel is not launched.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothKernelArgumentTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        String src = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/Kernel.java")), StandardCharsets.UTF_8);
        check(src.contains("--bluetooth-socket"), "flag present");
        check(src.contains("--wifi-socket"), "Wi-Fi flag preserved");
        check(src.contains("Device.current(c) == Device.IOS18 && BluetoothLink.supported(c)"),
                "F18 device + support gate");
        check(src.contains("bluetoothSocket.isAbsolute()"), "absolute path check");
        check(src.contains("BluetoothLink.path(c)"), "Guest home discovery.sock");
        check(!src.contains("--carplay-bluetooth"), "no CarPlay Bluetooth flag");
        check(!src.toLowerCase().contains("carplay"), "no CarPlay");
        String link = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothLink.java")), StandardCharsets.UTF_8);
        check(link.contains("new File(Device.IOS18.home(c), \"discovery.sock\")"), "path matches Host");
        System.out.println("BluetoothKernelArgumentTest: ok (MOCK)");
    }
}
