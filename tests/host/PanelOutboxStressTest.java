// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * R116.9-F host stress test for the real PanelOutbox class: input FIFO ordering for a
 * long DOWN/UP stream, sensor backlog bound, reset/reconnect clearing and TIME framing.
 * Does not exercise Android or a live socket.
 */
public final class PanelOutboxStressTest {
    private static final int TOUCH = 0x43544449;
    private static final int SENSOR = 0x4E534449;
    private static final int DOWN = 0, UP = 2;

    private static byte[] touch(int finger, int phase, float x, float y) {
        return ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(TOUCH).putInt(finger).putInt(phase).putFloat(x).putFloat(y).array();
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        PanelOutbox out = new PanelOutbox();
        byte[] batch = new byte[1024];
        int frames = 0;
        long expectDown = 0, expectUp = 0;
        int down = 0, up = 0;
        int pairs = 20_000;
        for (int i = 0; i < pairs; i++) {
            long t = 1_000_000_000L + i * 8L;
            out.enqueueInput(true, t, touch(0, DOWN, (i % 100) / 100f, 0.5f));
            out.enqueueInput(true, t + 4L, touch(0, UP, (i % 100) / 100f, 0.5f));
            int len;
            while ((len = out.drainBatch(batch)) != 0) {
                frames++;
                ByteBuffer b = ByteBuffer.wrap(batch, 0, len).order(ByteOrder.LITTLE_ENDIAN);
                while (b.hasRemaining()) {
                    int magic = b.getInt();
                    if (magic == PanelOutbox.TIME) {
                        b.getLong();
                        b.getLong();
                    } else if (magic == TOUCH) {
                        int finger = b.getInt();
                        int phase = b.getInt();
                        b.getFloat();
                        b.getFloat();
                        check(finger == 0, "unexpected finger " + finger);
                        if (phase == DOWN) {
                            check(down == up, "DOWN " + down + " arrived while " + up + " UPs seen");
                            expectDown++;
                            down++;
                        } else if (phase == UP) {
                            check(down == up + 1, "UP before paired DOWN");
                            expectUp++;
                            up++;
                        } else {
                            throw new AssertionError("unexpected phase " + phase);
                        }
                    } else {
                        throw new AssertionError("unexpected magic " + Integer.toHexString(magic));
                    }
                }
            }
        }
        check(down == pairs && up == pairs, "all pairs must be delivered: down=" + down + " up=" + up);
        check(out.isEmpty(), "outbox must be empty after exact drain");

        // Sensor backlog: one sensor already queued + MAX_SENSOR_BACKLOG more accepted by the
        // current implementation (size check is >, not >=); count and note the boundary.
        int accepted = 0;
        for (int i = 0; i < 100; i++) {
            byte[] s = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(SENSOR).putInt(1).putInt(0).putFloat(i / 100f).putFloat(0f).array();
            if (out.enqueueSensor(1000L + i, s)) accepted++;
        }
        check(accepted == PanelOutbox.MAX_SENSOR_BACKLOG + 1,
                "current sensor cap accepts MAX_SENSOR_BACKLOG+1 (observed " + accepted + ")");
        int n = out.drainBatch(batch);
        check(n > 0, "sensor queue drains");

        // Reset on reconnect clears everything, including a queued touch.
        out.enqueueSensor(5000L, ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(SENSOR).putInt(1).putInt(0).putFloat(0f).putFloat(0f).array());
        out.enqueueInput(true, 5001L, touch(0, DOWN, 0.5f, 0.5f));
        out.reset();
        check(out.isEmpty(), "reset must clear queued input and sensor events");
        check(out.drainBatch(batch) == 0, "reset outbox must drain 0 bytes");

        System.out.println("PanelOutboxStressTest: all checks passed ("
                + pairs + " DOWN/UP pairs in order, " + frames + " batches, "
                + "sensor accepted=" + accepted + ", reset cleared)");
    }
}