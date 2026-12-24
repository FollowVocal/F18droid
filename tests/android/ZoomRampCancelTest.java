// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.os.Handler;
import java.lang.reflect.Method;

public final class ZoomRampCancelTest {
    static final class RecordingHandler extends Handler {
        int posts, removes, runs;
        @Override public boolean post(Runnable r) { posts++; return true; }
        @Override public void removeCallbacks(Runnable r) { removes++; }
    }

    public static void main(String[] args) throws Exception {
        Activity activity = new Activity();
        CameraLink link = CameraLinkTestSupport.newLink(activity);
        RecordingHandler h = new RecordingHandler();
        CameraLinkTestSupport.set(link, "handler", h);
        Method setZoom = CameraLink.class.getDeclaredMethod("setZoomRatio", float.class, long.class);
        setZoom.setAccessible(true);
        CameraLinkTestSupport.clearLog();
        setZoom.invoke(link, 2.0f, 0L);
        setZoom.invoke(link, 3.0f, 0L);
        setZoom.invoke(link, 1.0f, 0L);
        CameraLinkTestSupport.assertLog("camera-zoom ramp replace previous=2.0 next=3.0");
        CameraLinkTestSupport.assertLog("camera-zoom ramp replace previous=3.0 next=1.0");
        if (h.posts != 3 || h.removes != 3)
            throw new AssertionError("ramp pending not cancelled: posts=" + h.posts + " removes=" + h.removes);
        Object pending = CameraLinkTestSupport.get(link, "pendingGuestZoom");
        if (!(pending instanceof Float) || Math.abs((Float) pending - 1.0f) > 1e-5f)
            throw new AssertionError("latest zoom is not pending: " + pending);
        System.out.println("ZoomRampCancelTest: PASS");
    }
}
