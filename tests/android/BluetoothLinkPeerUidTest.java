// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline same-UID credential policy and source-contract test.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothLinkPeerUidTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        check(BluetoothLinkProtocol.sameUid(10234, 10234), "same UID allowed");
        check(!BluetoothLinkProtocol.sameUid(10234, 10235), "different UID rejected");
        check(!BluetoothLinkProtocol.sameUid(-1, 10234), "missing credential rejected");
        String src = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothLink.java")), StandardCharsets.UTF_8);
        check(src.contains("peer.getPeerCredentials().getUid()"), "SO_PEERCRED read");
        check(src.contains("BluetoothLinkProtocol.sameUid("), "same-UID gate");
        check(src.contains("android.os.Process.myUid()"), "own UID comparison");
        System.out.println("BluetoothLinkPeerUidTest: ok (MOCK)");
    }
}
