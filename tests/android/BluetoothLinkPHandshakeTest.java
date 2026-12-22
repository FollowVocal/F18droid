// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline minimal 'P' classification and source-contract test.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothLinkPHandshakeTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        byte[] p = {'P'};
        check(BluetoothLinkProtocol.classify(p, 1) == BluetoothLinkProtocol.POWER_NOTICE,
                "single byte P is power notice");
        check(BluetoothLinkProtocol.FIRST_BYTE_POLL_MS == 350, "350 ms first-byte poll");
        check(BluetoothLinkProtocol.classify(new byte[]{'P', 'P'}, 2) == BluetoothLinkProtocol.UNSUPPORTED,
                "overlong P rejected");
        String src = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothLink.java")), StandardCharsets.UTF_8);
        check(src.contains("POWER_NOTICE"), "P path");
        check(src.contains("adapterOn(activity)"), "adapter state checked");
        check(src.contains("recent.hasInput()"), "explicit input check");
        check(src.contains("requestAccess()"), "permission path");
        check(src.contains("reconcile.run()"), "reconcile path");
        check(!src.contains("Os.write"), "P writes no response bytes (upstream semantics)");
        System.out.println("BluetoothLinkPHandshakeTest: ok (MOCK)");
    }
}
