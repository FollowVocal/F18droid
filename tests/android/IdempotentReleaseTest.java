// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;

/** HOST MOCK: repeated release() is idempotent and never double-releases. */
public final class IdempotentReleaseTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodec.releaseCount = 0;
        MediaCodec c = new MediaCodec("c2.mock.avc");
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 16, 16);
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        VideoEncoderLink link = new VideoEncoderLink(c, "c2.mock.avc", 16, 16, 30);
        link.release(); link.release(); link.release();
        if (MediaCodec.releaseCount != 1) throw new AssertionError("double release: " + MediaCodec.releaseCount);
        if (c.getNameAfterRelease) throw new AssertionError("getName after release");
        System.out.println("IdempotentReleaseTest: PASS");
    }
}
