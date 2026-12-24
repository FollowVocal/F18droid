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

public final class EncoderNegotiationTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodecList.infos.clear();
        MediaCodecInfo info = new MediaCodecInfo();
        info.bitrateMin = 1000; info.bitrateMax = 100000000;
        MediaCodecList.infos.add(info);
        MediaCodec.throwOnStart = false;
        MediaCodec.releaseCount = 0;
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(header);
        d.writeInt(16); d.writeInt(16); d.flush();
        LocalSocket socket = new LocalSocket();
        socket.setInputStream(new ByteArrayInputStream(header.toByteArray()));
        VideoEncoderLink.serve(socket);
        if (MediaCodec.nextInstance == null || !MediaCodec.nextInstance.configured
                || !MediaCodec.nextInstance.started)
            throw new AssertionError("encoder was not configured/started");
        if (MediaCodec.releaseCount != 1)
            throw new AssertionError("encoder not released once: " + MediaCodec.releaseCount);
        // Negotiation chooses the bitrate range and clamps when required.
        if (VideoEncoderLink.clampBitrate(500, 1000, 100000) != 1000
                || VideoEncoderLink.clampBitrate(200000, 1000, 100000) != 100000
                || VideoEncoderLink.clampBitrate(5000, 1000, 100000) != 5000)
            throw new AssertionError("bitrate clamp policy wrong");
        System.out.println("EncoderNegotiationTest: PASS");
    }
}
