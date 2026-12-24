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

/** HOST MOCK: codec name is cached once and never queried after release. */
public final class CodecNameCacheTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodecList.infos.clear();
        MediaCodecList.infos.add(new MediaCodecInfo());
        MediaCodec.releaseCount = 0;
        byte[] header = header();
        LocalSocket socket = new LocalSocket();
        socket.setInputStream(new ByteArrayInputStream(header));
        VideoEncoderLink.serve(socket);
        MediaCodec c = MediaCodec.nextInstance;
        if (c == null) throw new AssertionError("codec not created");
        if (c.getNameCalls != 1) throw new AssertionError("codec name not cached once: " + c.getNameCalls);
        if (c.getNameAfterRelease) throw new AssertionError("getName called after release");
        if (MediaCodec.releaseCount != 1) throw new AssertionError("releaseCount=" + MediaCodec.releaseCount);
        System.out.println("CodecNameCacheTest: PASS");
    }
    static byte[] header() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeInt(16); d.writeInt(16); d.flush();
        return b.toByteArray();
    }
}
