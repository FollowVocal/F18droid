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

/** HOST MOCK: input EOF queues codec EOS and the writer drains the EOS output buffer. */
public final class EosDrainTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodecList.infos.clear();
        MediaCodecList.infos.add(new MediaCodecInfo());
        MediaCodec.releaseCount = 0;
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(in);
        d.writeInt(16); d.writeInt(16);
        int nv12 = 16 * 16 * 3 / 2;
        byte[] frame = new byte[1 + nv12];
        d.write(frame); d.write(frame); d.flush();
        LocalSocket socket = new LocalSocket();
        socket.setInputStream(new ByteArrayInputStream(in.toByteArray()));
        VideoEncoderLink.serve(socket);
        MediaCodec c = MediaCodec.nextInstance;
        if (!c.eosQueued) throw new AssertionError("EOS input buffer was not queued");
        if (c.eosOutputReleased != 1) throw new AssertionError("EOS output not drained: " + c.eosOutputReleased);
        // 2 parameter sets (4+4 each) + 2 frames (4+8 each) = 40 bytes.
        if (socket.getOutputStreamSize() != 40)
            throw new AssertionError("unexpected output size=" + socket.getOutputStreamSize());
        if (MediaCodec.releaseCount != 1) throw new AssertionError("releaseCount=" + MediaCodec.releaseCount);
        if (c.getNameAfterRelease) throw new AssertionError("getName after release");
        System.out.println("EosDrainTest: PASS");
    }
}
