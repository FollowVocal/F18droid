// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.net.Credentials;
import android.net.LocalSocket;
import android.os.Process;
import java.io.ByteArrayInputStream;

public final class CameraLinkUIDRejectTest {
    public static void main(String[] args) throws Exception {
        Process.MY_UID = 1000;
        CameraLink link = CameraLinkTestSupport.newLink(new Activity());
        LocalSocket peer = new LocalSocket();
        peer.setPeerCredentials(new Credentials(1234));
        peer.setInputStream(new ByteArrayInputStream(new byte[]{5}));
        CameraLinkTestSupport.clearLog();
        CameraLinkTestSupport.invokeHandle(link, peer);
        CameraLinkTestSupport.assertLog("client uid peer=1234 self=1000 result=reject");
        CameraLinkTestSupport.assertNoLog("client mode=");
        CameraLinkTestSupport.assertNoLog("client accepted");
        if (peer.closeCount != 1) throw new AssertionError("rejected socket not closed");
        System.out.println("CameraLinkUIDRejectTest: PASS");
    }
}
