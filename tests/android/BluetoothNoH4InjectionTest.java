// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline source-contract test proving H4 injection gates are unchanged.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothNoH4InjectionTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        String main = read("kernel/main.cpp");
        check(main.contains("if (bluetooth_socket)"), "only explicit socket enters gate");
        check(main.contains("if (!bluetooth::supported(model.machine, model.os_build, bluetooth::socket_path))"),
                "supported() gate");
        check(main.contains("bluetooth::socket_path = nullptr;"), "unsupported becomes null");
        check(main.contains("BT_HCI_TRANSPORT="), "external override safety check");
        String proc = read("kernel/proc.cpp");
        check(proc.contains("if (bluetooth::socket_path && bluetooth::daemon(gpath)) out[n++] = bluetooth::kTransport;"),
                "only bluetoothd gets transport env when enabled");
        String bsd = read("kernel/bsd.cpp");
        check(bsd.contains("if (bluetooth::socket_path &&") && bsd.contains("!bluetooth::daemon(g_exe_path)"),
                "only bluetoothd opens H4 endpoints");
        String iokit = read("kernel/iokit.cpp");
        check(iokit.contains("void add_bluetooth_services() {\n  if (!bluetooth::socket_path) return;"),
                "IOKit Bluetooth only with socket_path");
        String sysctl = read("kernel/bsd_sysctl.cpp");
        check(sysctl.contains("kern.hv_vmm_present") && sysctl.contains("!bluetooth::socket_path"),
                "idle bluetoothd fallback retained");
        check(sysctl.contains("kern.idroid.bluetooth") && sysctl.contains("bluetooth::socket_path != nullptr"),
                "kernel H4 state exported");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(!link.contains("BT_HCI_TRANSPORT") && !link.contains("bluetoothd")
                && !link.contains("socket_path ="), "Host does not inject H4");
        String kernel = read("app/src/dev/idroid/panel/Kernel.java");
        check(!kernel.contains("BT_HCI_TRANSPORT"), "Host Kernel.java does not inject env");
        System.out.println("BluetoothNoH4InjectionTest: ok (MOCK)");
    }
}
