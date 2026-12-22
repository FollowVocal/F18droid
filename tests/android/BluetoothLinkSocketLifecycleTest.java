// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline single-peer lifecycle and source-contract test; no Android socket is opened.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothLinkSocketLifecycleTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        BluetoothLinkProtocol.Lifecycle l = new BluetoothLinkProtocol.Lifecycle();
        check(!l.isClosed(), "starts open");
        check(l.beginPeer(), "first peer enters");
        check(!l.beginPeer(), "second peer rejected");
        l.endPeer();
        check(l.beginPeer(), "peer slot reusable after close");
        check(l.close(), "first close wins");
        check(l.isClosed(), "closed flag");
        check(!l.close(), "close is idempotent");
        check(!l.beginPeer(), "closed lifecycle rejects peers");
        String src = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothLink.java")), StandardCharsets.UTF_8);
        check(src.contains("\"bluetooth-discovery\""), "worker thread named");
        check(src.contains("lifecycle.beginPeer()"), "single effective peer");
        check(src.contains("current = null"), "current peer cleared");
        check(src.contains("discovery.pause()"), "discovery state paused");
        check(src.contains("shutdown(bound.getFileDescriptor())"), "listener unblocked");
        check(src.contains("listener.close()"), "listener released");
        check(!src.contains("startDiscovery") && !src.contains("startScan")
                && !src.contains("createBond") && !src.contains("connectGatt")
                && !src.contains("BluetoothLeScanner"), "no discovery/pair/GATT");
        System.out.println("BluetoothLinkSocketLifecycleTest: ok (MOCK)");
    }
}
