// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class AVCEncoderLifecycleTest {
    public static void main(String[] args) throws Exception {
        VideoEncoderStateTest.main(new String[0]);
        EncoderNegotiationTest.main(new String[0]);
        EncoderReleaseTest.main(new String[0]);
        System.out.println("AVCEncoderLifecycleTest OK");
    }
}
