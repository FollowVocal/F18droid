// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline socket-path policy and source-contract test; no real socket or device radio.
package dev.idroid.panel;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothLinkSocketPathTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        File home = new File("/data/user/0/dev.idroid.panel/files/ios18");
        check(BluetoothLinkProtocol.validSocketPath(new File(home, "discovery.sock"), home),
                "home/discovery.sock is valid");
        check(!BluetoothLinkProtocol.validSocketPath(new File(home, "other.sock"), home),
                "only discovery.sock is accepted");
        check(!BluetoothLinkProtocol.validSocketPath(new File("discovery.sock"), new File("relative")),
                "relative paths rejected");
        check(!BluetoothLinkProtocol.validSocketPath(null, home), "null rejected");
        String src = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(src.contains("new File(Device.IOS18.home(c), \"discovery.sock\")"),
                "Guest home/discovery.sock");
        check(src.contains("LocalSocket.SOCKET_SEQPACKET"), "SOCK_SEQPACKET");
        check(src.contains("LocalSocketAddress.Namespace.FILESYSTEM"), "FILESYSTEM namespace");
        check(src.contains("OsConstants.S_ISSOCK"), "socket file type check");
        check(src.contains("st.st_uid != android.os.Process.myUid()"), "UID ownership check");
        check(!src.contains("SOCK_STREAM") && !src.contains("SOCK_DGRAM"), "not stream/dgram");
        System.out.println("BluetoothLinkSocketPathTest: ok (MOCK)");
    }
}
