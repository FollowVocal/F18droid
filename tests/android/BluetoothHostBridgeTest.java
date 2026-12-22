// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline Bluetooth state-machine test; no adapter, device or radio is accessed.
package dev.idroid.panel;

public final class BluetoothHostBridgeTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        BluetoothHostState s = new BluetoothHostState();
        check(s.adapterState() == BluetoothHostState.STATE_OFF, "starts off");
        check(s.snapshot().contains("adapter=off"), "off snapshot");
        s.setAdapterState(BluetoothHostState.STATE_ON);
        check(s.adapterOn(), "adapter on");
        s.beginScan(false);
        check("le".equals(s.scanKind()), "LE scan active");
        s.beginScan(true);
        check("classic".equals(s.scanKind()), "Classic scan active");
        s.endScan();
        check("none".equals(s.scanKind()), "scan stopped");
        s.onBondChanged("11:22:33:44:55:66", BluetoothHostState.BOND_BONDED);
        s.onBondChanged("AA:BB:CC:DD:EE:FF", BluetoothHostState.BOND_BONDING);
        check(s.bondedCount() == 1, "only bonded counted");
        check(s.bondState("11:22:33:44:55:66") == BluetoothHostState.BOND_BONDED, "bond state");
        check(s.snapshot().contains("bonded=1"), "bonded snapshot");

        check(BluetoothHostState.canPair(true, true, true, BluetoothHostState.BOND_NONE),
                "pair allowed when permitted");
        check(!BluetoothHostState.canPair(true, true, false, BluetoothHostState.BOND_NONE),
                "pair denied without permission");
        check(!BluetoothHostState.canPair(true, false, true, BluetoothHostState.BOND_NONE),
                "pair denied when adapter off");
        check(!BluetoothHostState.canPair(true, true, true, BluetoothHostState.BOND_BONDED),
                "already paired");
        check("bonded".equals(BluetoothHostState.bondName(BluetoothHostState.BOND_BONDED)),
                "bond label");
        System.out.println("BluetoothHostBridgeTest: ok (MOCK)");
    }
}