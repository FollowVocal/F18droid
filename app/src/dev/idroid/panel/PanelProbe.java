// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Bounded, side-effect-free liveness probe for a guest's panel link.
 *
 * <p>This does blocking socket I/O and must never be called from the Android UI thread.
 * Kernel.switchTo() additionally rejects a main-thread call before reaching this class.
 * A refused connection, a connect/read timeout or a closed peer all mean "the old panel
 * is gone" and return false; a healthy panel that answers with its power word returns true.
 */
final class PanelProbe {
    static final int CONNECT_TIMEOUT_MS = 300;
    static final int READ_TIMEOUT_MS = 1000;
    /** 'IDPW': also the first thing a panel server sends (PanelLink.POWER). */
    static final int POWER = 0x57504449;

    private PanelProbe() { }

    static boolean answers(int port) {
        return answers(port, POWER);
    }

    static boolean answers(int port, int expectedPower) {
        if (port <= 0) return false;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(READ_TIMEOUT_MS);
            InputStream stream = socket.getInputStream();
            byte[] magic = new byte[4];
            new DataInputStream(stream).readFully(magic);
            return ByteBuffer.wrap(magic).order(ByteOrder.LITTLE_ENDIAN).getInt() == expectedPower;
        } catch (IOException e) {
            return false;
        }
    }
}