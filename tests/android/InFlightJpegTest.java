// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.net.LocalSocket;
import java.lang.reflect.Method;

public final class InFlightJpegTest {
    public static void main(String[] args) throws Exception {
        Activity activity = new Activity();
        CameraLink link = CameraLinkTestSupport.newLink(activity);
        LocalSocket socket = new LocalSocket();
        Object client = CameraLinkTestSupport.newClient(socket, false, false);
        CameraLinkTestSupport.set(client, "inFlightJpegStills", 2);
        Method finish = CameraLink.class.getDeclaredMethod("finishInFlightJpeg", client.getClass());
        finish.setAccessible(true);
        finish.invoke(link, client);
        if ((Integer) CameraLinkTestSupport.get(client, "inFlightJpegStills") != 1)
            throw new AssertionError("in-flight must decrement from 2 to 1");
        finish.invoke(link, client);
        finish.invoke(link, client);
        if ((Integer) CameraLinkTestSupport.get(client, "inFlightJpegStills") != 0)
            throw new AssertionError("in-flight must never go below zero");
        // JPEG mode must not drain deferred shots while another JPEG still is in flight.
        CameraLinkTestSupport.set(client, "inFlightJpegStills", 1);
        CameraLinkTestSupport.set(client, "pendingStillShots", 1);
        CameraLinkTestSupport.set(link, "current", client);
        CameraLinkTestSupport.set(link, "activeClient", client);
        Method drain = CameraLink.class.getDeclaredMethod("drainDeferredStillShots", client.getClass());
        drain.setAccessible(true);
        drain.invoke(link, client);
        if ((Integer) CameraLinkTestSupport.get(client, "pendingStillShots") != 1)
            throw new AssertionError("deferred shot drained while still in flight");
        System.out.println("InFlightJpegTest: PASS");
    }
}
