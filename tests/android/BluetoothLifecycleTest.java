// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline lifecycle test; permission revocation and adapter changes are simulated.
package dev.idroid.panel;

public final class BluetoothLifecycleTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        BluetoothHostState s = new BluetoothHostState();
        s.setAdapterState(BluetoothHostState.STATE_ON);
        s.beginScan(false);
        s.gattConnecting("02:00:00:00:00:0C");
        s.gattReady();
        int before = s.eventCount();
        s.setAdapterState(BluetoothHostState.STATE_OFF);
        check(!s.adapterOn(), "adapter off");
        check("none".equals(s.scanKind()), "off cancels scan");
        check(s.snapshot().contains("gatt=idle"), "off clears GATT");
        check(s.snapshot().contains("connected=none"), "off clears connection");
        check(s.eventCount() == before + 1, "off is one lifecycle event");

        s.setAdapterState(BluetoothHostState.STATE_TURNING_ON);
        check(s.snapshot().contains("adapter=turning_on"), "turning on");
        s.setAdapterState(BluetoothHostState.STATE_ON);
        s.beginScan(true);
        s.endScan();
        s.endScan();
        check("none".equals(s.scanKind()), "duplicate end is safe");
        s.reset();
        check(s.snapshot().contains("last_error=none"), "reset clears error");
        s.setAdapterState(BluetoothHostState.STATE_TURNING_OFF);
        check(s.snapshot().contains("adapter=turning_off"), "turning off");
        System.out.println("BluetoothLifecycleTest: ok (MOCK)");
    }
}