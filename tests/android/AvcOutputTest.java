// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

public final class AvcOutputTest {
    public static void main(String[] args) throws Exception {
        Method parse = VideoEncoderLink.class.getDeclaredMethod("encoderParameterSets", ByteBuffer.class, ByteBuffer.class);
        parse.setAccessible(true);
        ByteBuffer sps = ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1f});
        ByteBuffer pps = ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x68, (byte) 0xce, 0x3c, (byte) 0x80});
        byte[][] sets = (byte[][]) parse.invoke(null, sps, pps);
        if (sets.length != 2 || sets[0].length != 4 || sets[1].length != 4)
            throw new AssertionError("unexpected SPS/PPS sizes");
        if ((sets[0][0] & 0xff) != 0x67 || (sets[1][0] & 0xff) != 0x68)
            throw new AssertionError("NAL headers wrong");
        // Annex B start code and trailing padding are stripped, not included in the payload.
        ByteBuffer padded = ByteBuffer.wrap(new byte[]{0, 0, 0, 0, 0, 1, 0x67, 0x42, 0, 0, 0});
        ByteBuffer ppsOnly = ByteBuffer.wrap(new byte[]{0, 0, 1, 0x68, (byte) 0xce, 0x3c, (byte) 0x80, 0, 0});
        byte[][] sets2 = (byte[][]) parse.invoke(null, padded, ppsOnly);
        if (sets2[0].length != 2 || sets2[1].length != 4)
            throw new AssertionError("padding not stripped correctly");
        // Extra data after a parameter set must be rejected.
        boolean threw = false;
        try {
            parse.invoke(null, ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1f,
                            0, 0, 1, 0x68, (byte) 0xce, 0x3c, (byte) 0x80}),
                    ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x68, (byte) 0xce, 0x3c, (byte) 0x80}));
        } catch (ReflectiveOperationException e) {
            threw = e.getCause() instanceof java.io.IOException;
        }
        if (!threw) throw new AssertionError("extra AVC parameter data accepted");
        System.out.println("AvcOutputTest: PASS");
    }
}
