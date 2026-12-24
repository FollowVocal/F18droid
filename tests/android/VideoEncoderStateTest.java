// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;

/** HOST MOCK: state machine transitions and single release, not a real MediaCodec test. */
public final class VideoEncoderStateTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodec.releaseCount = 0;
        MediaCodec codec = new MediaCodec("c2.mock.avc");
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 16, 16);
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        VideoEncoderLink link = new VideoEncoderLink(codec, "c2.mock.avc", 16, 16, 30);
        if (link.state() != VideoEncoderLink.State.STARTED)
            throw new AssertionError("expected STARTED got " + link.state());
        link.requestStop();
        if (link.state() != VideoEncoderLink.State.STOPPING)
            throw new AssertionError("expected STOPPING got " + link.state());
        link.release();
        if (link.state() != VideoEncoderLink.State.RELEASED)
            throw new AssertionError("expected RELEASED got " + link.state());
        if (MediaCodec.releaseCount != 1) throw new AssertionError("releaseCount=" + MediaCodec.releaseCount);
        if (codec.getNameAfterRelease) throw new AssertionError("getName called after release");
        System.out.println("VideoEncoderStateTest: PASS");
    }
}
