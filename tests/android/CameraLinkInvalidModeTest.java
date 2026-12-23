// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.net.Credentials;
import android.net.LocalSocket;
import android.os.Process;
import java.io.ByteArrayInputStream;

public final class CameraLinkInvalidModeTest {
    public static void main(String[] args) throws Exception {
        Process.MY_UID = 1000;
        CameraLink link = CameraLinkTestSupport.newLink(new Activity());
        int[] invalid = {0, 4, 9, -1};
        for (int mode : invalid) {
            LocalSocket peer = new LocalSocket();
            peer.setPeerCredentials(new Credentials(1000));
            byte[] bytes = mode < 0 ? new byte[0] : new byte[]{(byte) mode};
            peer.setInputStream(new ByteArrayInputStream(bytes));
            CameraLinkTestSupport.clearLog();
            CameraLinkTestSupport.invokeHandle(link, peer);
            CameraLinkTestSupport.assertLog("client uid peer=1000 self=1000 result=pass");
            CameraLinkTestSupport.assertLog("client mode=" + mode + " kind=invalid");
            CameraLinkTestSupport.assertLog("client reject mode=" + mode + " kind=invalid");
            CameraLinkTestSupport.assertNoLog("client accepted");
            if (peer.closeCount != 1) throw new AssertionError("invalid-mode socket not closed");
        }
        System.out.println("CameraLinkInvalidModeTest: PASS");
    }
}
