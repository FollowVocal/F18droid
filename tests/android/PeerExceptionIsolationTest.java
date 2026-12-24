// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.net.LocalSocket;
import android.os.Process;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;

/** HOST MOCK: mode-8 Peer exception is isolated; Host CameraLink keeps accepting Peers. */
public final class PeerExceptionIsolationTest {
    public static void main(String[] args) throws Exception {
        Process.MY_UID = 1000;
        android.os.Build.VERSION.SDK_INT = 36;
        CameraLink link = CameraLinkTestSupport.newLink(new Activity());
        LocalSocket badAvc = new LocalSocket() {
            @Override public OutputStream getOutputStream() throws IOException {
                throw new IOException("simulated encoder socket failure");
            }
        };
        byte[] stream = new byte[]{8, 0, 0, 0, 16, 0, 0, 0, 16};
        badAvc.setInputStream(new ByteArrayInputStream(stream));
        CameraLinkTestSupport.clearLog();
        // Must return normally: no RuntimeException/IOException escapes the camera-peer.
        CameraLinkTestSupport.invokeHandle(link, badAvc);
        CameraLinkTestSupport.assertLog("camera-avc peer failed; Host stays alive");
        CameraLinkTestSupport.assertLog("simulated encoder socket failure");
        if (badAvc.closeCount != 1) throw new AssertionError("failed Peer socket not closed once");
        // Host remains alive: a later Peer still reaches handleClient.
        LocalSocket next = new LocalSocket();
        next.setInputStream(new ByteArrayInputStream(new byte[]{99}));
        CameraLinkTestSupport.invokeHandle(link, next);
        CameraLinkTestSupport.assertLog("client mode=99 kind=invalid");
        System.out.println("PeerExceptionIsolationTest: PASS");
    }
}
