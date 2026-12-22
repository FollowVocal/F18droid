// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * R117.1.3.3 MOCK-verifiable table of the upstream Bluetooth panel protocol.
 *
 * Values are taken from tiann/iDroid upstream/main 0e4b8034/aa2d258a:
 * BluetoothLink.handle(), BluetoothPairing.onReceive()/offer()/check(),
 * BluetoothDiscovery.record()/accessory()/bond() and kernel/bluetooth.cpp
 * (kernel is read-only reference; it was not modified).
 */
final class BluetoothPanelProtocol {
    private BluetoothPanelProtocol() { }

    enum Direction { KERNEL_TO_HOST, HOST_TO_KERNEL }

    static final int FIRST_BYTE_POLL_MS = 350;
    static final int SCAN_MS = 10_000;
    static final int VISIBILITY_POLL_MS = 350;
    static final int VISIBILITY_WAIT_MS = 1_500;
    static final int ROUTE_DELAY_MS = 200;
    static final int GATT_CONNECT_TIMEOUT_MS = 12_000;
    static final int GATT_OPERATION_TIMEOUT_MS = 10_000;
    static final int GATT_IDLE_TIMEOUT_MS = 60_000;
    static final int BOND_VISIBLE_SECONDS = 45;
    static final int LE_RECORD_MAX_ADVERTISING = 62;
    static final int LE_RECORD_HEADER = 9;

    static final char POWER = 'P';
    static final char INQUIRY = 'I';
    static final char VISIBILITY = 'V';
    static final char CLASSIC_SELECT = 'C';
    static final char GATT = 'G';
    static final char IAP_LISTENER = 'J';
    static final char VISIBILITY_DONE = 'D';
    static final char BONDED = 'B';
    static final char SERIAL = 'S';
    static final char RESUME = 'R';
    static final char PAIR_APPROVAL = 'Y';
    static final char PAIR_READY = 'A';

    static final class Message {
        final char id;
        final Direction direction;
        final int length;      // exact length; 0 means "no message bytes" (silent LE)
        final String name;
        final String response;

        Message(char id, Direction direction, int length, String name, String response) {
            this.id = id;
            this.direction = direction;
            this.length = length;
            this.name = name;
            this.response = response;
        }
    }

    static final Message SILENT_LE = new Message((char) 0, Direction.KERNEL_TO_HOST, 0,
            "silent LE scan", "one or more LE records; host closes after SCAN_MS");
    static final Message MSG_P = new Message(POWER, Direction.KERNEL_TO_HOST, 1,
            "Power Notice", "no response bytes");
    static final Message MSG_I = new Message(INQUIRY, Direction.KERNEL_TO_HOST, 1,
            "Classic Inquiry", "Classic result records or socket close on finish");
    static final Message MSG_V = new Message(VISIBILITY, Direction.KERNEL_TO_HOST, 1,
            "Visibility request", "Guest sends D; Host then requests discoverable/pairing");
    static final Message MSG_C = new Message(CLASSIC_SELECT, Direction.KERNEL_TO_HOST, 7,
            "Classic device selection", "Y or A/S pairing feedback records");
    static final Message MSG_G = new Message(GATT, Direction.KERNEL_TO_HOST, 8,
            "GATT request", "Y when ready, then GATT reply records");
    static final Message MSG_J = new Message(IAP_LISTENER, Direction.KERNEL_TO_HOST, 1,
            "iAP/CarPlay listener", "socket ownership; requires active inquiry and runtime flag");
    static final Message MSG_D = new Message(VISIBILITY_DONE, Direction.KERNEL_TO_HOST, 1,
            "Visibility done", "Host continues after V and D");
    static final Message MSG_B = new Message(BONDED, Direction.HOST_TO_KERNEL, 1,
            "Android bonded feedback", "Guest marks routing and sends C");
    static final Message MSG_S = new Message(SERIAL, Direction.HOST_TO_KERNEL, 1,
            "Serial/RFCOMM hint", "Guest marks serial peer and sends S/C");
    static final Message MSG_R = new Message(RESUME, Direction.HOST_TO_KERNEL, 1,
            "Link key/audio resume", "Guest marks resume and sends C");
    static final Message MSG_Y = new Message(PAIR_APPROVAL, Direction.HOST_TO_KERNEL, 1,
            "Pairing approval", "Guest verifies and completes pairing");
    static final Message MSG_A = new Message(PAIR_READY, Direction.HOST_TO_KERNEL, 2,
            "Pairing ready/confirm", "byte 0 = A, byte 1 = key size; Guest sends '?' to verify");

    static final Message[] ALL = {MSG_P, MSG_I, MSG_V, MSG_C, MSG_G, MSG_J,
            MSG_D, MSG_B, MSG_S, MSG_R, MSG_Y, MSG_A};

    static Message message(char id) {
        for (Message m : ALL) if (m.id == id) return m;
        return null;
    }

    /** Classifies one explicit panel record; 0 bytes is the upstream silent LE path. */
    static Message classify(byte[] data, int length) {
        if (length == 0) return SILENT_LE;
        if (data == null || length < 0 || length > 9) return null;
        Message m = message((char) (data[0] & 255));
        if (m == null || m.length != length) return null;
        return m;
    }

    /** Host response/follow-up expected for each upstream request direction. */
    static boolean hostResponseAllowed(char request, char response) {
        switch (request) {
            case CLASSIC_SELECT: return response == PAIR_APPROVAL || response == PAIR_READY
                    || response == SERIAL;
            case GATT: return response == PAIR_APPROVAL;
            case VISIBILITY: return response == PAIR_APPROVAL || response == PAIR_READY
                    || response == SERIAL || response == BONDED || response == RESUME;
            default: return false;
        }
    }

    static boolean unknownRejected(int firstByte) {
        return message((char) firstByte) == null;
    }

    /** LE record header is 9 bytes and advertisement bytes are bounded to 62. */
    static boolean validLeRecordLength(int length) {
        return length >= LE_RECORD_HEADER
                && length <= LE_RECORD_HEADER + LE_RECORD_MAX_ADVERTISING;
    }

    /** Upstream accessor record: 6-byte address + 2-byte CoD + signed RSSI + UTF-8 name. */
    static boolean validAccessoryLength(int length) {
        return length >= 9 && length <= 258;
    }

    /** Upstream bond record: 6-byte address + 2-byte CoD + 1-byte state + UTF-8 name. */
    static boolean validBondLength(int length) {
        return length >= 9 && length <= 257;
    }
}