// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** HOST MOCK: ACK must echo the exact captureId and timestamp of the pending capture. */
public final class CaptureIdMatchingTest {
    public static void main(String[] args) {
        StillAck.Tracker t = new StillAck.Tracker();
        StillAck.Tracker.Entry e = t.expect("cap-1-aaaa", 11L, 100L);
        StillAck wrongId = new StillAck("cap-1-bbbb", 11L, 0, 10, 200L, 0);
        if (t.onAck(wrongId, 200L).kind != StillAck.Tracker.Kind.CAPTURE_ID_MISMATCH)
            throw new AssertionError("mismatched captureId accepted");
        if (e.isAcked() || !e.isPending()) throw new AssertionError("entry changed on mismatch");
        StillAck wrongTs = new StillAck("cap-1-aaaa", 12L, 0, 10, 200L, 0);
        if (t.onAck(wrongTs, 200L).kind != StillAck.Tracker.Kind.UNKNOWN_CAPTURE)
            throw new AssertionError("unknown timestamp accepted");
        StillAck good = new StillAck("cap-1-aaaa", 11L, 0, 10, 200L, 0);
        if (t.onAck(good, 200L).kind != StillAck.Tracker.Kind.MATCHED) throw new AssertionError("valid ACK rejected");
        System.out.println("CaptureIdMatchingTest: PASS");
    }
}
