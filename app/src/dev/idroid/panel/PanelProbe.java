// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

/**
 * Bounded, side-effect-free liveness probe for a guest's panel link (R118-C-FIX-03).
 *
 * <p>This does blocking socket I/O and must never be called from the Android UI thread.
 * Kernel.switchTo() rejects a main-thread call before reaching this class. A probe returns
 * an explicit {@link PanelProbeResult}:
 * <ul>
 *   <li>{@link PanelProbeResult#RESPONDED}: a complete 16-byte little-endian panel power
 *       header arrived with magic 'IDPW', on in {0,1}, 0 &lt;= refresh &lt;= 1000 and the
 *       reserved word 0.</li>
 *   <li>{@link PanelProbeResult#PEER_DISCONNECTED}: the peer accepted the connection and
 *       closed it cleanly before sending any byte. Any partial header followed by EOF is a
 *       protocol error, never a clean disconnect.</li>
 *   <li>{@link PanelProbeResult#TIMEOUT}: connect or read timed out.</li>
 *   <li>{@link PanelProbeResult#PROTOCOL_ERROR}: bad magic, invalid fields, incomplete
 *       response, or a transport error after partial bytes.</li>
 *   <li>{@link PanelProbeResult#CONNECTION_REFUSED}: nothing listens on the port.</li>
 *   <li>{@link PanelProbeResult#IO_ERROR}: another transport error before any response.</li>
 *   <li>{@link PanelProbeResult#CANCELLED}: the caller cancelled before completion.</li>
 * </ul>
 * Runtime exceptions such as Android's NetworkOnMainThreadException are not caught here.
 */
final class PanelProbe {
    static final int CONNECT_TIMEOUT_MS = 300;
    static final int READ_TIMEOUT_MS = 1000;
    /** 'IDPW': also the first thing a panel server sends (PanelLink.POWER). */
    static final int POWER = 0x57504449;
    /** u32 magic, u32 on, u32 refresh rate, u32 reserved. */
    static final int HEADER_BYTES = 16;
    static final int MAX_REFRESH_HZ = 1000;

    private PanelProbe() { }

    static PanelProbeResult probe(int port) {
        return probe(port, POWER, null);
    }

    static PanelProbeResult probe(int port, BooleanSupplier cancelled) {
        return probe(port, POWER, cancelled);
    }

    static PanelProbeResult probe(int port, int expectedPower) {
        return probe(port, expectedPower, null);
    }

    static PanelProbeResult probe(int port, int expectedPower, BooleanSupplier cancelled) {
        if (isCancelled(cancelled)) return PanelProbeResult.CANCELLED;
        if (port <= 0) return PanelProbeResult.CONNECTION_REFUSED;
        try (Socket socket = new Socket()) {
            try {
                socket.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
            } catch (SocketTimeoutException e) {
                return isCancelled(cancelled) ? PanelProbeResult.CANCELLED : PanelProbeResult.TIMEOUT;
            } catch (ConnectException e) {
                return isCancelled(cancelled) ? PanelProbeResult.CANCELLED : PanelProbeResult.CONNECTION_REFUSED;
            } catch (IOException e) {
                return isCancelled(cancelled) ? PanelProbeResult.CANCELLED : PanelProbeResult.IO_ERROR;
            }
            if (isCancelled(cancelled)) return PanelProbeResult.CANCELLED;
            try {
                socket.setSoTimeout(READ_TIMEOUT_MS);
            } catch (IOException e) {
                return isCancelled(cancelled) ? PanelProbeResult.CANCELLED : PanelProbeResult.IO_ERROR;
            }
            final InputStream stream;
            try {
                stream = socket.getInputStream();
            } catch (IOException e) {
                return isCancelled(cancelled) ? PanelProbeResult.CANCELLED : PanelProbeResult.IO_ERROR;
            }
            byte[] header = new byte[HEADER_BYTES];
            int read = 0;
            while (read < HEADER_BYTES) {
                final int n;
                try {
                    n = stream.read(header, read, HEADER_BYTES - read);
                } catch (SocketTimeoutException e) {
                    return isCancelled(cancelled) ? PanelProbeResult.CANCELLED : PanelProbeResult.TIMEOUT;
                } catch (IOException e) {
                    if (isCancelled(cancelled)) return PanelProbeResult.CANCELLED;
                    return read == 0 ? PanelProbeResult.IO_ERROR : PanelProbeResult.PROTOCOL_ERROR;
                }
                if (n < 0) {
                    return read == 0 ? PanelProbeResult.PEER_DISCONNECTED : PanelProbeResult.PROTOCOL_ERROR;
                }
                if (n == 0) return PanelProbeResult.IO_ERROR;
                read += n;
                if (read < HEADER_BYTES && isCancelled(cancelled)) return PanelProbeResult.CANCELLED;
            }
            if (isCancelled(cancelled)) return PanelProbeResult.CANCELLED;
            ByteBuffer frame = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            int magic = frame.getInt();
            int on = frame.getInt();
            int refresh = frame.getInt();
            int reserved = frame.getInt();
            if (magic != expectedPower) return PanelProbeResult.PROTOCOL_ERROR;
            if (on != 0 && on != 1) return PanelProbeResult.PROTOCOL_ERROR;
            if (refresh < 0 || refresh > MAX_REFRESH_HZ) return PanelProbeResult.PROTOCOL_ERROR;
            if (reserved != 0) return PanelProbeResult.PROTOCOL_ERROR;
            return PanelProbeResult.RESPONDED;
        } catch (IOException e) {
            return isCancelled(cancelled) ? PanelProbeResult.CANCELLED : PanelProbeResult.IO_ERROR;
        }
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return cancelled != null && cancelled.getAsBoolean();
    }
}