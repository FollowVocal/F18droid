// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal Guest StillImage ACK (R117-CAMERA-10.11).
 *
 * <p>Wire frame: {@code [tag=2][int32 captureIdLen][captureId UTF-8][int64 timestampNs]
 * [int32 status][int32 byteCount][int64 guestTimestampMs][int32 errorCode]}, all little-endian.
 * The captureId and timestampNs echo the host's tag=3 JPEG still frame; the host checks both
 * against its pending capture table before marking the Guest StillImage delivery confirmed.</p>
 */
final class StillAck {
    static final int TAG = 2;
    static final int STATUS_OK = 0;
    static final int STATUS_REJECTED = 1;

    final String captureId;
    final long timestampNs;
    final int status;
    final int byteCount;
    final long guestTimestampMs;
    final int errorCode;

    StillAck(String captureId, long timestampNs, int status, int byteCount,
             long guestTimestampMs, int errorCode) {
        this.captureId = captureId == null ? "" : captureId;
        this.timestampNs = timestampNs;
        this.status = status;
        this.byteCount = byteCount;
        this.guestTimestampMs = guestTimestampMs;
        this.errorCode = errorCode;
    }

    byte[] frame() {
        byte[] id = captureId.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(1 + 4 + id.length + 8 + 4 + 4 + 8 + 4)
                .order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) TAG);
        b.putInt(id.length);
        b.put(id);
        b.putLong(timestampNs);
        b.putInt(status);
        b.putInt(byteCount);
        b.putLong(guestTimestampMs);
        b.putInt(errorCode);
        return b.array();
    }

    /** Parse the bytes after the tag byte. Returns null when the frame is truncated or absurd. */
    static StillAck parseBody(byte[] body) {
        if (body == null || body.length < 4) return null;
        ByteBuffer b = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
        int len = b.getInt();
        if (len < 0 || len > 256 || body.length != 4 + len + 8 + 4 + 4 + 8 + 4) return null;
        byte[] id = new byte[len];
        b.get(id);
        long ts = b.getLong();
        int status = b.getInt();
        int bytes = b.getInt();
        long guestTs = b.getLong();
        int error = b.getInt();
        return new StillAck(new String(id, StandardCharsets.UTF_8), ts, status, bytes, guestTs, error);
    }

    static byte[] bodyFromHostFrame(byte[] hostFrame, String captureId, int byteCount) {
        byte[] id = captureId == null ? new byte[0] : captureId.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(4 + id.length + 8 + 4 + 4 + 8 + 4)
                .order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(id.length);
        b.put(id);
        b.putLong(hostTimestamp(hostFrame));
        b.putInt(STATUS_OK);
        b.putInt(byteCount);
        b.putLong(System.currentTimeMillis());
        b.putInt(0);
        return b.array();
    }

    static long hostTimestamp(byte[] hostFrame) {
        if (hostFrame == null || hostFrame.length < 9) return 0L;
        return ByteBuffer.wrap(hostFrame, 1, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }

    /** Host-side pending capture table. No Gallery deletion path exists here by design. */
    static final class Tracker {
        enum Kind { MATCHED, DUPLICATE, CAPTURE_ID_MISMATCH, UNKNOWN_CAPTURE, GUEST_FAILURE, WRONG_STATUS }
        static final class AckResult {
            final Kind kind;
            final Entry entry;
            AckResult(Kind kind, Entry entry) { this.kind = kind; this.entry = entry; }
        }
        static final class Entry {
            final String captureId;
            final long timestampNs;
            final long deliveredAtMs;
            int status = 0; // 0 pending, 1 acked, 2 guest failed, 3 timeout
            int ackCount;
            long ackedAtMs;
            StillAck lastAck;
            Entry(String captureId, long timestampNs, long deliveredAtMs) {
                this.captureId = captureId;
                this.timestampNs = timestampNs;
                this.deliveredAtMs = deliveredAtMs;
            }
            synchronized boolean isPending() { return status == 0; }
            synchronized boolean isAcked() { return status == 1; }
            synchronized boolean isFailed() { return status == 2; }
            synchronized boolean isTimedOut() { return status == 3; }
        }

        private final Map<Long, Entry> pending = new LinkedHashMap<>();
        private final List<Entry> history = new ArrayList<>();

        synchronized Entry expect(String captureId, long timestampNs, long nowMs) {
            Entry e = new Entry(captureId == null ? "" : captureId, timestampNs, nowMs);
            pending.put(timestampNs, e);
            return e;
        }

        synchronized Entry lookup(long timestampNs) { return pending.get(timestampNs); }

        synchronized AckResult onAck(StillAck ack, long nowMs) {
            if (ack == null) return new AckResult(Kind.WRONG_STATUS, null);
            Entry e = pending.get(ack.timestampNs);
            if (e == null) return new AckResult(Kind.UNKNOWN_CAPTURE, null);
            if (!ack.captureId.equals(e.captureId))
                return new AckResult(Kind.CAPTURE_ID_MISMATCH, e);
            synchronized (e) {
                e.ackCount++;
                e.lastAck = ack;
                if (e.status != 0)
                    return new AckResult(Kind.DUPLICATE, e);
                if (ack.status != STATUS_OK) {
                    e.status = 2;
                    e.ackedAtMs = nowMs;
                    return new AckResult(Kind.GUEST_FAILURE, e);
                }
                e.status = 1;
                e.ackedAtMs = nowMs;
                return new AckResult(Kind.MATCHED, e);
            }
        }

        /** Timeout is diagnostic only: callers must never delete an already committed Gallery photo. */
        synchronized List<Entry> expire(long nowMs, long timeoutMs) {
            List<Entry> out = new ArrayList<>();
            for (Entry e : pending.values()) {
                synchronized (e) {
                    if (e.status == 0 && nowMs - e.deliveredAtMs >= timeoutMs) {
                        e.status = 3;
                        out.add(e);
                    }
                }
            }
            history.addAll(out);
            return out;
        }

        synchronized int pendingCount() {
            int n = 0;
            for (Entry e : pending.values()) synchronized (e) { if (e.status == 0) n++; }
            return n;
        }
    }
}