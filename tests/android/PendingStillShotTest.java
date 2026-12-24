// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.net.LocalSocket;
import java.lang.reflect.Method;

public final class PendingStillShotTest {
    public static void main(String[] args) throws Exception {
        Activity activity = new Activity();
        CameraLink link = CameraLinkTestSupport.newLink(activity);
        LocalSocket socket = new LocalSocket();
        Object client = CameraLinkTestSupport.newClient(socket, false, false);
        CameraLinkTestSupport.set(link, "current", client);
        // Capture arrives before a session exists: defer, never drop.
        Method captureStill = CameraLink.class.getDeclaredMethod("captureStill", client.getClass());
        captureStill.setAccessible(true);
        captureStill.invoke(link, client);
        int pending = (Integer) CameraLinkTestSupport.get(client, "pendingStillShots");
        if (pending != 1) throw new AssertionError("pendingStillShots expected 1 got " + pending);
        // Deferred during an in-flight non-JPEG still as well.
        CameraLinkTestSupport.set(link, "activeClient", client);
        CameraLinkTestSupport.set(link, "session", new android.hardware.camera2.CameraCaptureSession());
        CameraLinkTestSupport.set(client, "pendingStillShots", 0);
        CameraLinkTestSupport.set(client, "inFlightJpegStills", 1);
        CameraLinkTestSupport.set(link, "stillReaderIsJpeg", false);
        captureStill.invoke(link, client);
        pending = (Integer) CameraLinkTestSupport.get(client, "pendingStillShots");
        if (pending != 1) throw new AssertionError("deferred in-flight expected 1 got " + pending);
        System.out.println("PendingStillShotTest: PASS");
    }
}
