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
import java.io.IOException;
import java.io.OutputStream;

/** HOST MOCK: a Peer socket output failure does not escape, leak, or query released codec. */
public final class EncoderDisconnectTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        MediaCodecList.infos.clear();
        MediaCodecList.infos.add(new MediaCodecInfo());
        MediaCodec.releaseCount = 0;
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(in);
        d.writeInt(16); d.writeInt(16);
        byte[] frame = new byte[1 + 16 * 16 * 3 / 2];
        d.write(frame); d.write(frame); d.flush();
        LocalSocket socket = new LocalSocket() {
            int count;
            @Override public OutputStream getOutputStream() throws IOException {
                return new OutputStream() {
                    @Override public void write(int b) throws IOException { throw new IOException("peer disconnected"); }
                    @Override public void write(byte[] b, int off, int len) throws IOException {
                        count += len;
                        if (count > 8) throw new IOException("peer disconnected");
                    }
                };
            }
        };
        socket.setInputStream(new ByteArrayInputStream(in.toByteArray()));
        // Must not throw IOException/RuntimeException to the peer or Host.
        VideoEncoderLink.serve(socket);
        MediaCodec c = MediaCodec.nextInstance;
        if (MediaCodec.releaseCount != 1) throw new AssertionError("releaseCount=" + MediaCodec.releaseCount);
        if (c == null || c.getNameAfterRelease) throw new AssertionError("getName after release");
        System.out.println("EncoderDisconnectTest: PASS");
    }
}
