// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** HOST MOCK: repeated Guest ACK does not resubmit/save the photo twice. */
public final class DuplicateAckTest {
    public static void main(String[] args) {
        StillAck.Tracker t = new StillAck.Tracker();
        StillAck.Tracker.Entry e = t.expect("cap-dup", 77L, 100L);
        StillAck ack = new StillAck("cap-dup", 77L, 0, 100, 150L, 0);
        if (t.onAck(ack, 150L).kind != StillAck.Tracker.Kind.MATCHED) throw new AssertionError("first ACK");
        StillAck.Tracker.AckResult second = t.onAck(ack, 160L);
        if (second.kind != StillAck.Tracker.Kind.DUPLICATE)
            throw new AssertionError("duplicate not detected: " + second.kind);
        if (e.ackCount != 2 || !e.isAcked()) throw new AssertionError("duplicate handling corrupted state");
        System.out.println("DuplicateAckTest: PASS");
    }
}
