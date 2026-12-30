// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic local panel peer for R118-C-FIX-03 host tests. */
final class PanelTestServer implements Closeable {
    enum Mode { RESPOND, SILENT, CLOSE_CLEAN, PARTIAL, BAD_MAGIC, BIG_ENDIAN, BAD_ON, BAD_REFRESH, BAD_RESERVED }

    final AtomicInteger accepts = new AtomicInteger();
    private final ServerSocket server;
    private final Mode mode;
    private final Thread thread;
    private volatile boolean closed;

    PanelTestServer(Mode mode) throws IOException {
        this.mode = mode;
        this.server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        this.thread = new Thread(this::serve, "panel-test-server-" + mode);
        this.thread.setDaemon(true);
        this.thread.start();
    }

    int port() { return server.getLocalPort(); }

    private void serve() {
        while (!closed) {
            try (Socket s = server.accept()) {
                accepts.incrementAndGet();
                if (!respond(s)) break;
            } catch (IOException e) {
                if (!closed) continue;
                break;
            }
        }
    }

    private boolean respond(Socket s) throws IOException {
        switch (mode) {
            case RESPOND:
                writeHeader(s, PanelProbe.POWER, 1, 60, 0);
                return true;
            case SILENT:
                try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
                return false;
            case CLOSE_CLEAN:
                return false;
            case PARTIAL: {
                OutputStream out = s.getOutputStream();
                out.write(new byte[] {0x49, 0x44});
                out.flush();
                return false;
            }
            case BAD_MAGIC:
                writeHeader(s, 0x12345678, 1, 60, 0);
                return true;
            case BIG_ENDIAN: {
                ByteBuffer b = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(PanelProbe.POWER);
                s.getOutputStream().write(b.array());
                s.getOutputStream().flush();
                return false;
            }
            case BAD_ON:
                writeHeader(s, PanelProbe.POWER, 2, 60, 0);
                return true;
            case BAD_REFRESH:
                writeHeader(s, PanelProbe.POWER, 1, PanelProbe.MAX_REFRESH_HZ + 1, 0);
                return true;
            case BAD_RESERVED:
                writeHeader(s, PanelProbe.POWER, 1, 60, 7);
                return true;
            default:
                return false;
        }
    }

    static void writeHeader(Socket s, int magic, int on, int refresh, int reserved) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(PanelProbe.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(magic).putInt(on).putInt(refresh).putInt(reserved);
        OutputStream out = s.getOutputStream();
        out.write(b.array());
        out.flush();
    }

    @Override public void close() {
        closed = true;
        try { server.close(); } catch (IOException ignored) { }
        try { thread.join(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
}