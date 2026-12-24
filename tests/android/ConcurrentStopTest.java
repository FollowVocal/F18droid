// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import java.util.concurrent.CountDownLatch;

/** HOST MOCK: concurrent stop/close calls release MediaCodec exactly once. */
public final class ConcurrentStopTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodec.releaseCount = 0;
        MediaCodec c = new MediaCodec("c2.mock.avc");
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 16, 16);
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        final VideoEncoderLink link = new VideoEncoderLink(c, "c2.mock.avc", 16, 16, 30);
        int n = 8;
        CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(n);
        for (int i = 0; i < n; i++) new Thread(() -> {
            try { start.await(); link.requestStop(); link.release(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { done.countDown(); }
        }).start();
        start.countDown();
        done.await();
        if (MediaCodec.releaseCount != 1)
            throw new AssertionError("concurrent release count=" + MediaCodec.releaseCount);
        if (c.getNameAfterRelease) throw new AssertionError("getName after release");
        if (link.state() != VideoEncoderLink.State.RELEASED)
            throw new AssertionError("state=" + link.state());
        System.out.println("ConcurrentStopTest: PASS");
    }
}
