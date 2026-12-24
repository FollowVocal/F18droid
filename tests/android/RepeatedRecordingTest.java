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

/** HOST MOCK: three sequential sessions each create/start/EOS/release once (not real device). */
public final class RepeatedRecordingTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodecList.infos.clear();
        MediaCodecList.infos.add(new MediaCodecInfo());
        for (int i = 0; i < 3; i++) {
            MediaCodec.releaseCount = 0;
            ByteArrayOutputStream in = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(in);
            d.writeInt(16); d.writeInt(16);
            byte[] frame = new byte[1 + 16 * 16 * 3 / 2];
            d.write(frame); d.write(frame); d.flush();
            LocalSocket socket = new LocalSocket();
            socket.setInputStream(new ByteArrayInputStream(in.toByteArray()));
            VideoEncoderLink.serve(socket);
            MediaCodec c = MediaCodec.nextInstance;
            if (MediaCodec.releaseCount != 1)
                throw new AssertionError("session " + i + " releaseCount=" + MediaCodec.releaseCount);
            if (c == null || c.getNameAfterRelease || !c.eosQueued || c.eosOutputReleased != 1)
                throw new AssertionError("session " + i + " lifecycle incomplete");
            if (socket.getOutputStreamSize() != 40)
                throw new AssertionError("session " + i + " output size=" + socket.getOutputStreamSize());
        }
        System.out.println("RepeatedRecordingTest: PASS");
    }
}
