// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.net.ServerSocket;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** HOST MOCK: R118-C-FIX-03 PanelProbe result semantics (P4 Test 1-5, 7). */
public final class PanelProbeTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        testResponded();
        testSilentTimeout();
        testPeerDisconnected();
        testPartialAndBadProtocol();
        testConnectionRefused();
        testCancelled();
        System.out.println("PanelProbeTest: PASS");
    }

    private static void testResponded() throws Exception {
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.RESPOND)) {
            PanelProbeResult r = PanelProbe.probe(s.port());
            check(r == PanelProbeResult.RESPONDED, "valid 16-byte power header must be RESPONDED: " + r);
            check(r.allowsDeviceSwitch(), "RESPONDED allows switch");
            check(s.accepts.get() == 1, "one connection");
        }
    }

    private static void testSilentTimeout() throws Exception {
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.SILENT)) {
            long start = System.nanoTime();
            PanelProbeResult r = PanelProbe.probe(s.port());
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(r == PanelProbeResult.TIMEOUT, "silent panel must be TIMEOUT: " + r);
            check(!r.allowsDeviceSwitch(), "TIMEOUT must not allow switch");
            check(ms >= PanelProbe.READ_TIMEOUT_MS - 100 && ms < 2500, "bounded timeout took " + ms);
        }
    }

    private static void testPeerDisconnected() throws Exception {
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.CLOSE_CLEAN)) {
            PanelProbeResult r = PanelProbe.probe(s.port());
            check(r == PanelProbeResult.PEER_DISCONNECTED, "zero-byte clean close must be PEER_DISCONNECTED: " + r);
            check(r.allowsDeviceSwitch(), "qualified PEER_DISCONNECTED allows switch");
        }
    }

    private static void testPartialAndBadProtocol() throws Exception {
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.PARTIAL)) {
            check(PanelProbe.probe(s.port()) == PanelProbeResult.PROTOCOL_ERROR, "2 bytes then EOF is PROTOCOL_ERROR");
        }
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.BAD_MAGIC)) {
            check(PanelProbe.probe(s.port()) == PanelProbeResult.PROTOCOL_ERROR, "bad magic is PROTOCOL_ERROR");
        }
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.BIG_ENDIAN)) {
            check(PanelProbe.probe(s.port()) == PanelProbeResult.PROTOCOL_ERROR, "old 4-byte big-endian word is PROTOCOL_ERROR");
        }
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.BAD_ON)) {
            check(PanelProbe.probe(s.port()) == PanelProbeResult.PROTOCOL_ERROR, "invalid on field is PROTOCOL_ERROR");
        }
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.BAD_REFRESH)) {
            check(PanelProbe.probe(s.port()) == PanelProbeResult.PROTOCOL_ERROR, "out-of-range refresh is PROTOCOL_ERROR");
        }
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.BAD_RESERVED)) {
            check(PanelProbe.probe(s.port()) == PanelProbeResult.PROTOCOL_ERROR, "nonzero reserved word is PROTOCOL_ERROR");
        }
        // A valid magic but missing the rest of the protocol header (old 4-byte mock) is partial EOF.
        try (ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            Thread peer = new Thread(() -> {
                try (java.net.Socket s = server.accept()) {
                    s.getOutputStream().write(new byte[] {0x49, 0x44, 0x50, 0x57});
                    s.getOutputStream().flush();
                } catch (Exception ignored) { }
            });
            peer.start();
            check(PanelProbe.probe(server.getLocalPort()) == PanelProbeResult.PROTOCOL_ERROR,
                    "4-byte old style response is incomplete header -> PROTOCOL_ERROR");
            peer.join(2000);
        }
    }

    private static void testConnectionRefused() throws Exception {
        int closedPort;
        try (ServerSocket s = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            closedPort = s.getLocalPort();
        }
        check(PanelProbe.probe(closedPort) == PanelProbeResult.CONNECTION_REFUSED,
                "closed port must be CONNECTION_REFUSED");
        check(PanelProbe.probe(0) == PanelProbeResult.CONNECTION_REFUSED,
                "invalid port must be CONNECTION_REFUSED (conservative)");
    }

    private static void testCancelled() throws Exception {
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.RESPOND)) {
            AtomicBoolean cancelled = new AtomicBoolean(true);
            check(PanelProbe.probe(s.port(), cancelled::get) == PanelProbeResult.CANCELLED,
                    "pre-cancelled probe returns CANCELLED");
            check(s.accepts.get() == 0, "pre-cancelled probe never connects");
        }
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.SILENT)) {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(150);
            BooleanSupplierSupplier supplier = new BooleanSupplierSupplier(until);
            long start = System.nanoTime();
            PanelProbeResult r = PanelProbe.probe(s.port(), supplier::get);
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(r == PanelProbeResult.CANCELLED, "cancellation during silent read returns CANCELLED: " + r);
            check(ms < 2500, "bounded cancellation wait took " + ms);
        }
    }

    /** Java 8 friendly delayed flag. */
    private static final class BooleanSupplierSupplier {
        private final long untilNanos;
        BooleanSupplierSupplier(long untilNanos) { this.untilNanos = untilNanos; }
        boolean get() { return System.nanoTime() >= untilNanos; }
    }
}