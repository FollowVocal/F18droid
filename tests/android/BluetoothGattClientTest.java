// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline GATT state test; no BLE controller or GATT server is accessed.
package dev.idroid.panel;

public final class BluetoothGattClientTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        BluetoothHostState s = new BluetoothHostState();
        s.setAdapterState(BluetoothHostState.STATE_ON);
        String addr = "02:00:00:00:00:0B";
        s.gattConnecting(addr);
        check(s.snapshot().contains("gatt=connecting"), "connecting");
        check(s.snapshot().contains("connected=" + addr), "address recorded");
        s.gattDiscovering();
        check(s.snapshot().contains("gatt=discovering"), "discovering services");
        s.gattReady();
        check(s.snapshot().contains("gatt=ready"), "ready");
        check(s.snapshot().contains("last_error=none"), "no error");
        s.gattError("read_status_5");
        check(s.snapshot().contains("gatt=error"), "error state");
        check(s.snapshot().contains("last_error=read_status_5"), "error detail");
        s.gattConnecting(addr);
        check(s.snapshot().contains("last_error=none"), "reconnect clears error");
        s.gattDisconnected();
        check(s.snapshot().contains("gatt=idle"), "disconnect idle");
        check(s.snapshot().contains("connected=none"), "disconnect clears address");
        System.out.println("BluetoothGattClientTest: ok (MOCK)");
    }
}