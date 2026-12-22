// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;

/**
 * R117.1.3.1 MOCK-testable core of the minimal Host H4 service.
 *
 * This is intentionally only the power notice ('P') and the socket/peer safety checks:
 * discovery, pairing, GATT and Audio remain closed in this stage. The Android class
 * {@link BluetoothLink} owns the real LocalServerSocket and invokes these checks.
 */
final class BluetoothLinkProtocol {
    /** First-byte poll used by upstream BluetoothLink for an explicit vs silent connection. */
    static final int FIRST_BYTE_POLL_MS = 350;
    static final int MAX_REQUEST = 9;

    static final int NO_MESSAGE = 0;      // timeout or silent (LE) connection
    static final int POWER_NOTICE = 1;    // 'P'
    static final int UNSUPPORTED = 2;     // any other command or malformed frame

    private BluetoothLinkProtocol() { }

    /** Same-UID peer credential check (SO_PEERCRED / LocalSocket.getPeerCredentials). */
    static boolean sameUid(int peerUid, int myUid) {
        return peerUid == myUid;
    }

    /**
     * The only path this Host service may bind: an absolute
     * {@code <guest-home>/discovery.sock}. The caller still checks the file type and owner.
     */
    static boolean validSocketPath(File path, File home) {
        if (path == null || home == null || !home.isAbsolute() || !path.isAbsolute()) return false;
        return path.getPath().equals(new File(home, "discovery.sock").getPath());
    }

    /**
     * Minimal protocol: only a one-byte 'P' is accepted. Everything else is rejected; a
     * silent connection is not treated as an LE scan in this stage.
     */
    static int classify(byte[] request, int length) {
        if (length <= 0) return NO_MESSAGE;
        if (length == 1 && request != null && request[0] == 'P') return POWER_NOTICE;
        return UNSUPPORTED;
    }

    /**
     * Single-peer lifecycle. The Android listener owns one peer at a time; close() is
     * idempotent and releases any waiters. A new BluetoothLink instance starts open.
     */
    static final class Lifecycle {
        private boolean closed;
        private boolean peer;

        synchronized boolean beginPeer() {
            if (closed || peer) return false;
            peer = true;
            return true;
        }

        synchronized void endPeer() {
            peer = false;
        }

        synchronized boolean close() {
            if (closed) return false;
            closed = true;
            peer = false;
            return true;
        }

        synchronized boolean isClosed() {
            return closed;
        }

        synchronized boolean hasPeer() {
            return peer;
        }
    }
}