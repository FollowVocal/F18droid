// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** HOST MOCK: Guest rejected StillImage is recorded as failure, never as success. */
public final class GuestDeliveryFailureTest {
    public static void main(String[] args) {
        StillAck.Tracker t = new StillAck.Tracker();
        StillAck.Tracker.Entry e = t.expect("cap-fail", 88L, 100L);
        StillAck fail = new StillAck("cap-fail", 88L, 1, 0, 150L, 0x5354494c);
        StillAck.Tracker.AckResult r = t.onAck(fail, 150L);
        if (r.kind != StillAck.Tracker.Kind.GUEST_FAILURE) throw new AssertionError("kind=" + r.kind);
        if (!e.isFailed() || e.isAcked()) throw new AssertionError("failure marked as success");
        if (t.pendingCount() != 0) throw new AssertionError("failed capture still pending");
        System.out.println("GuestDeliveryFailureTest: PASS");
    }
}
