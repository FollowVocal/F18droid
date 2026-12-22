// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline unsupported-command rejection test.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothLinkUnsupportedCommandTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        for (char c = 'A'; c <= 'Z'; c++) {
            if (c == 'P') continue;
            check(BluetoothLinkProtocol.classify(new byte[]{(byte) c}, 1)
                    == BluetoothLinkProtocol.UNSUPPORTED, "reject " + c);
        }
        check(BluetoothLinkProtocol.classify(new byte[]{'I'}, 1) == BluetoothLinkProtocol.UNSUPPORTED, "I closed");
        check(BluetoothLinkProtocol.classify(new byte[]{'V'}, 1) == BluetoothLinkProtocol.UNSUPPORTED, "V closed");
        check(BluetoothLinkProtocol.classify(new byte[]{'C'}, 1) == BluetoothLinkProtocol.UNSUPPORTED, "C closed");
        check(BluetoothLinkProtocol.classify(new byte[]{'G'}, 1) == BluetoothLinkProtocol.UNSUPPORTED, "G closed");
        check(BluetoothLinkProtocol.classify(new byte[]{'J'}, 1) == BluetoothLinkProtocol.UNSUPPORTED, "J closed");
        check(BluetoothLinkProtocol.classify(new byte[0], 0) == BluetoothLinkProtocol.NO_MESSAGE, "silent closed");
        String src = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothLink.java")), StandardCharsets.UTF_8);
        for (String forbidden : new String[]{"BluetoothInquiry", "BluetoothPairing", "BluetoothGattClient",
                "startScan", "createBond", "BluetoothLeScanner", "BluetoothProfile"}) {
            check(!src.contains(forbidden), "no " + forbidden);
        }
        System.out.println("BluetoothLinkUnsupportedCommandTest: ok (MOCK)");
    }
}
