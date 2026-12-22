// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * LEGACY / TRANSITION: pure state machine for the R117.1.1 Bluetooth Host Bridge.
 * Retained only for the read-only ConnectivityActivity status view in R117.1.3.1.
 * Mirrors Android adapter/bond/GATT states without importing Android types so the
 * bridge lifecycle, pairing transitions and error recovery are covered offline (MOCK).
 */
final class BluetoothHostState {
    // Values mirror BluetoothAdapter / BluetoothDevice / BluetoothProfile.
    static final int STATE_OFF = 10;
    static final int STATE_TURNING_ON = 11;
    static final int STATE_ON = 12;
    static final int STATE_TURNING_OFF = 13;
    static final int BOND_NONE = 10;
    static final int BOND_BONDING = 11;
    static final int BOND_BONDED = 12;

    static final String GATT_IDLE = "idle";
    static final String GATT_CONNECTING = "connecting";
    static final String GATT_DISCOVERING = "discovering";
    static final String GATT_READY = "ready";
    static final String GATT_ERROR = "error";

    private int adapterState = STATE_OFF;
    private String scan = "none";
    private String gatt = GATT_IDLE;
    private String connectedAddress = "";
    private String lastError = "";
    private int events;
    private final Map<String, Integer> bonds = new LinkedHashMap<>();

    synchronized void setAdapterState(int state) {
        adapterState = state;
        if (state != STATE_ON) {
            scan = "none";
            if (!GATT_IDLE.equals(gatt)) gatt = GATT_IDLE;
            connectedAddress = "";
        }
        events++;
    }

    synchronized int adapterState() { return adapterState; }

    synchronized boolean adapterOn() { return adapterState == STATE_ON; }

    synchronized void beginScan(boolean classic) {
        scan = classic ? "classic" : "le";
        events++;
    }

    synchronized void endScan() {
        if (!"none".equals(scan)) events++;
        scan = "none";
    }

    synchronized String scanKind() { return scan; }

    synchronized void onBondChanged(String address, int state) {
        if (address == null || address.isEmpty()) return;
        if (state == BOND_BONDED) bonds.put(address, state);
        else if (state == BOND_NONE) bonds.remove(address);
        else bonds.put(address, state);
        events++;
    }

    synchronized int bondState(String address) {
        Integer state = bonds.get(address);
        return state == null ? BOND_NONE : state;
    }

    synchronized int bondedCount() {
        int count = 0;
        for (Integer state : bonds.values()) if (state == BOND_BONDED) count++;
        return count;
    }

    synchronized void gattConnecting(String address) {
        connectedAddress = address == null ? "" : address;
        gatt = GATT_CONNECTING;
        lastError = "";
        events++;
    }

    synchronized void gattDiscovering() {
        if (GATT_CONNECTING.equals(gatt) || GATT_READY.equals(gatt)) gatt = GATT_DISCOVERING;
        events++;
    }

    synchronized void gattReady() {
        gatt = GATT_READY;
        lastError = "";
        events++;
    }

    synchronized void gattDisconnected() {
        gatt = GATT_IDLE;
        connectedAddress = "";
        events++;
    }

    synchronized void gattError(String error) {
        gatt = GATT_ERROR;
        connectedAddress = "";
        lastError = error == null ? "unknown" : error;
        events++;
    }

    synchronized void reset() {
        scan = "none";
        gatt = GATT_IDLE;
        connectedAddress = "";
        lastError = "";
        events++;
    }

    synchronized int eventCount() { return events; }

    /** Stable key=value snapshot for diagnostics and offline tests. */
    synchronized String snapshot() {
        return "version=1\n"
                + "adapter=" + adapterName(adapterState) + "\n"
                + "scan=" + scan + "\n"
                + "bonded=" + bondedCount() + "\n"
                + "gatt=" + gatt + "\n"
                + "connected=" + (connectedAddress.isEmpty() ? "none" : connectedAddress) + "\n"
                + "last_error=" + (lastError.isEmpty() ? "none" : lastError) + "\n";
    }

    static String adapterName(int state) {
        switch (state) {
            case STATE_OFF: return "off";
            case STATE_TURNING_ON: return "turning_on";
            case STATE_ON: return "on";
            case STATE_TURNING_OFF: return "turning_off";
            default: return "unknown";
        }
    }

    static boolean canPair(boolean supported, boolean adapterOn, boolean permitted, int bondState) {
        return supported && adapterOn && permitted && bondState != BOND_BONDED;
    }

    static String bondName(int state) {
        switch (state) {
            case BOND_NONE: return "none";
            case BOND_BONDING: return "bonding";
            case BOND_BONDED: return "bonded";
            default: return "unknown";
        }
    }
}