// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** HOST MOCK protocol: StillAck wire roundtrip + pending->matched transition. */
public final class GuestStillAckTest {
    public static void main(String[] args) {
        String id = "cap-123-abcdef0123456789";
        StillAck ack = new StillAck(id, 123456789L, StillAck.STATUS_OK, 4096, 1700000000123L, 0);
        byte[] frame = ack.frame();
        if (frame[0] != StillAck.TAG) throw new AssertionError("tag");
        byte[] body = new byte[frame.length - 1];
        System.arraycopy(frame, 1, body, 0, body.length);
        StillAck parsed = StillAck.parseBody(body);
        if (parsed == null || !id.equals(parsed.captureId) || parsed.timestampNs != 123456789L
                || parsed.status != 0 || parsed.byteCount != 4096 || parsed.errorCode != 0
                || parsed.guestTimestampMs != 1700000000123L)
            throw new AssertionError("roundtrip mismatch");
        StillAck.Tracker t = new StillAck.Tracker();
        StillAck.Tracker.Entry e = t.expect(id, 123456789L, 1000L);
        StillAck.Tracker.AckResult r = t.onAck(parsed, 1100L);
        if (r.kind != StillAck.Tracker.Kind.MATCHED || !e.isAcked()) throw new AssertionError("not matched: " + r.kind);
        if (t.pendingCount() != 0) throw new AssertionError("still pending");
        System.out.println("GuestStillAckTest: PASS");
    }
}
