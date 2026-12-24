// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.net.LocalSocket;
import android.os.Build;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;

public final class EncoderReleaseTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodecList.infos.clear();
        MediaCodecInfo info = new MediaCodecInfo();
        MediaCodecList.infos.add(info);
        MediaCodec.throwOnStart = true;
        MediaCodec.releaseCount = 0;
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(header);
        d.writeInt(16); d.writeInt(16); d.flush();
        LocalSocket socket = new LocalSocket();
        socket.setInputStream(new ByteArrayInputStream(header.toByteArray()));
        VideoEncoderLink.serve(socket);
        if (MediaCodec.releaseCount != 1)
            throw new AssertionError("failed encoder start did not release codec once: " + MediaCodec.releaseCount);
        // Unsupported codec (no NV12) must not create/leak a codec instance.
        MediaCodec.throwOnStart = false;
        MediaCodec.releaseCount = 0;
        MediaCodecList.infos.clear();
        MediaCodecInfo bad = new MediaCodecInfo();
        bad.colorFormats = new int[]{1};
        MediaCodecList.infos.add(bad);
        LocalSocket socket2 = new LocalSocket();
        socket2.setInputStream(new ByteArrayInputStream(header.toByteArray()));
        VideoEncoderLink.serve(socket2);
        if (MediaCodec.releaseCount != 0)
            throw new AssertionError("unsupported codec should not be created/released");
        System.out.println("EncoderReleaseTest: PASS");
    }
}
