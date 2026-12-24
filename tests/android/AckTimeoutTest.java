// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;

/** HOST MOCK: ACK timeout is diagnostic and never deletes an already committed Gallery photo. */
public final class AckTimeoutTest {
    public static void main(String[] args) throws Exception {
        StillAck.Tracker t = new StillAck.Tracker();
        StillAck.Tracker.Entry e = t.expect("cap-timeout", 55L, 1000L);
        if (!t.expire(3999L, 3000L).isEmpty()) throw new AssertionError("premature timeout");
        if (!e.isPending()) throw new AssertionError("pending changed early");
        // Stand-in for an Android Gallery row that must survive Guest ACK timeout.
        File gallery = File.createTempFile("f18droid-gallery-keep-", ".jpg");
        try {
            try (FileOutputStream out = new FileOutputStream(gallery)) { out.write(new byte[]{1, 2, 3}); }
            if (t.expire(4000L, 3000L).size() != 1 || !e.isTimedOut())
                throw new AssertionError("timeout not recorded");
            if (!gallery.exists() || gallery.length() != 3)
                throw new AssertionError("Gallery photo was deleted on ACK timeout");
        } finally { gallery.delete(); }
        System.out.println("AckTimeoutTest: PASS");
    }
}
