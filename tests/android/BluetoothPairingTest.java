// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline pairing-state test; no bonding request or Bluetooth adapter is used.
package dev.idroid.panel;

public final class BluetoothPairingTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        BluetoothHostState s = new BluetoothHostState();
        s.setAdapterState(BluetoothHostState.STATE_ON);
        String addr = "02:00:00:00:00:0A";
        check(s.bondState(addr) == BluetoothHostState.BOND_NONE, "unknown is none");
        s.onBondChanged(addr, BluetoothHostState.BOND_BONDING);
        check(s.bondState(addr) == BluetoothHostState.BOND_BONDING, "bonding");
        check(s.bondedCount() == 0, "bonding is not bonded");
        s.onBondChanged(addr, BluetoothHostState.BOND_BONDED);
        check(s.bondState(addr) == BluetoothHostState.BOND_BONDED, "bonded");
        check(s.bondedCount() == 1, "bonded count");
        s.onBondChanged(addr, BluetoothHostState.BOND_NONE);
        check(s.bondedCount() == 0, "unpaired clears state");
        s.onBondChanged("", BluetoothHostState.BOND_BONDED);
        check(s.bondedCount() == 0, "empty address ignored");
        check(BluetoothHostState.canPair(true, true, true, BluetoothHostState.BOND_BONDING),
                "failed/restarted bonding may be retried explicitly");
        System.out.println("BluetoothPairingTest: ok (MOCK)");
    }
}