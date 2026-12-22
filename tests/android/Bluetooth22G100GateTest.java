// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline 22G100 gate source-contract test; no Guest or device is started.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class Bluetooth22G100GateTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        String bt = read("kernel/bluetooth.cpp");
        check(bt.contains("bool supported(const char* machine, const char* build, const char* socket)"),
                "supported signature");
        check(bt.contains("!strcmp(machine, \"iPhone14,7\") && !strcmp(build, \"24B156\")"),
                "only iPhone14,7 + 24B156");
        check(bt.contains("*socket == '/'"), "absolute socket path");
        check(bt.contains("strlen(socket) < sizeof(sockaddr_un::sun_path)"), "socket path bound");
        check(!bt.contains("22G100"), "22G100 not in H4 controller gate");
        String main = read("kernel/main.cpp");
        check(main.contains("if (bluetooth_socket)"), "kernel socket wiring");
        check(main.contains("if (!bluetooth::supported(model.machine, model.os_build, bluetooth::socket_path))"),
                "main enforces supported()");
        check(main.contains("bluetooth::socket_path = nullptr;"), "22G100 path becomes nullptr");
        check(main.contains("BT_HCI_TRANSPORT="), "external override gate retained");
        String dev = read("app/src/dev/idroid/panel/Device.java");
        check(dev.contains("\"22G100\""), "F18 is 22G100");
        check(!dev.contains("\"24B156\""), "F18 does not spoof 24B156");
        System.out.println("Bluetooth22G100GateTest: ok (MOCK)");
    }
}
