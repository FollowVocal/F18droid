// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class CameraPreviewRegressionTest {
    public static void main(String[] args) throws Exception {
        CameraLinkMode5Test.main(new String[0]);
        CameraLinkInvalidModeTest.main(new String[0]);
        System.out.println("CameraPreviewRegressionTest OK");
    }
}
