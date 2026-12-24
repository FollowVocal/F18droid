// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.net.LocalSocket;
import java.lang.reflect.Method;

public final class LensSwitchReleaseTest {
    public static void main(String[] args) throws Exception {
        Activity activity = new Activity();
        CameraLink link = CameraLinkTestSupport.newLink(activity);
        Object first = CameraLinkTestSupport.newClient(new LocalSocket(), false, false);
        Object second = CameraLinkTestSupport.newClient(new LocalSocket(), false, true);
        CameraLinkTestSupport.set(link, "current", first);
        CameraLinkTestSupport.set(link, "activeClient", first);
        CameraLinkTestSupport.set(link, "generation", 5);
        Method releaseIf = CameraLink.class.getDeclaredMethod("releaseCameraIf", first.getClass());
        releaseIf.setAccessible(true);
        CameraLinkTestSupport.clearLog();
        // Switching to a new lens must not let the old client's release touch the new owner.
        releaseIf.invoke(link, second);
        if ((Integer) CameraLinkTestSupport.get(link, "generation") != 5)
            throw new AssertionError("non-owner release changed generation");
        if (CameraLinkTestSupport.get(link, "activeClient") != first)
            throw new AssertionError("non-owner release cleared active client");
        releaseIf.invoke(link, first);
        if ((Integer) CameraLinkTestSupport.get(link, "generation") != 6)
            throw new AssertionError("owner release did not advance generation");
        if (CameraLinkTestSupport.get(link, "activeClient") != null)
            throw new AssertionError("owner release left stale active client");
        CameraLinkTestSupport.assertLog("camera-preview release camera=false session=false reader=false still=false");
        System.out.println("LensSwitchReleaseTest: PASS");
    }
}
