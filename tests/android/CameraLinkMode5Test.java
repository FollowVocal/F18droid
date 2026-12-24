// SPDX-License-Identifier: GPL-3.0-or-later
// R117-CAMERA-10.9 Host-side CameraLink mode 5 tests.
// Scope: Android Host CameraLink accept/open state machine with fake Camera2.
// This is HOST mock coverage only; it is not Guest runtime or device PASS.
package dev.idroid.panel;

import android.app.Activity;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.net.LocalSocket;
import android.os.Handler;
import android.util.Size;
import java.io.IOException;
import java.io.InputStream;

public final class CameraLinkMode5Test {
    private static CameraManager fakeManager() {
        CameraManager cm = new CameraManager();
        cm.ids.add("0");
        CameraCharacteristics info = new CameraCharacteristics();
        info.put(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK);
        info.put(CameraCharacteristics.SENSOR_ORIENTATION, 90);
        info.put(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
                new StreamConfigurationMap(new Size[]{new Size(1920, 1080), new Size(1440, 1080)}));
        cm.characteristics.put("0", info);
        return cm;
    }

    private static CameraLink prepare(Activity activity) throws Exception {
        CameraLink link = CameraLinkTestSupport.newLink(activity);
        CameraLinkTestSupport.set(link, "zoomPeers", new java.util.ArrayList<LocalSocket>());
        CameraLinkTestSupport.set(link, "retry", (Runnable) () -> {});
        return link;
    }

    public static void main(String[] args) throws Exception {
        mode5AcceptAndOpen();
        socketDisconnect();
        camera2OpenFailure();
        System.out.println("CameraLinkMode5Test: PASS");
    }

    private static void mode5AcceptAndOpen() throws Exception {
        Activity activity = new Activity();
        CameraManager cm = fakeManager();
        activity.cameraManager = cm;
        CameraLink link = prepare(activity);
        CameraLinkTestSupport.clearLog();
        LocalSocket socket = new LocalSocket();
        socket.setInputStream(new InputStream() {
            private boolean sent;
            @Override public int read() {
                if (!sent) { sent = true; return 5; }
                return -1;
            }
        });
        CameraLinkTestSupport.invokeHandle(link, socket);
        CameraLinkTestSupport.assertLog("camera-preview client mode=5 kind=preview");
        CameraLinkTestSupport.assertLog("camera-preview client accepted mode=5 front=false wide=false");
        // EOF on guest socket must tear the client down, not leave it current.
        CameraLinkTestSupport.assertLog("stream ended");
        if (CameraLinkTestSupport.get(link, "current") != null)
            throw new AssertionError("mode 5 client remained current after EOF");
        // The Host Handler stub does not drain posted runnables, so open() is driven
        // explicitly for the mode=5 Client (same approach as CameraLinkOpenTraceTest).
        LocalSocket openSocket = new LocalSocket();
        Object client = CameraLinkTestSupport.newClient(openSocket, false, false);
        CameraLinkTestSupport.set(link, "current", client);
        CameraLinkTestSupport.clearLog();
        CameraLinkTestSupport.invokeOpen(link, client);
        if (cm.openCalls != 1 || !"0".equals(cm.openedId))
            throw new AssertionError("mode 5 open did not reach CameraManager.openCamera: calls=" + cm.openCalls);
        CameraLinkTestSupport.assertLog("open enter front=false wide=false mode=5");
        CameraLinkTestSupport.assertLog("open selected request=BACK camera_id=0");
        CameraLinkTestSupport.assertLog("CameraManager.openCamera camera_id=0");
    }

    private static void socketDisconnect() throws Exception {
        Activity activity = new Activity();
        activity.cameraManager = fakeManager();
        CameraLink link = prepare(activity);
        CameraLinkTestSupport.clearLog();
        LocalSocket socket = new LocalSocket();
        socket.setInputStream(new InputStream() {
            private boolean sent;
            @Override public int read() throws IOException {
                if (!sent) { sent = true; return 5; }
                throw new IOException("Connection reset by peer");
            }
        });
        CameraLinkTestSupport.invokeHandle(link, socket);
        CameraLinkTestSupport.assertLog("Capture connection closed");
        CameraLinkTestSupport.assertLog("stream ended");
        if (CameraLinkTestSupport.get(link, "current") != null)
            throw new AssertionError("disconnected client remained current");
    }

    private static void camera2OpenFailure() throws Exception {
        Activity activity = new Activity();
        CameraManager cm = new CameraManager() {
            @Override public void openCamera(String id, android.hardware.camera2.CameraDevice.StateCallback cb, Handler h)
                    throws CameraAccessException {
                throw new CameraAccessException(3, "in use");
            }
        };
        cm.ids.add("0");
        CameraCharacteristics info = new CameraCharacteristics();
        info.put(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK);
        info.put(CameraCharacteristics.SENSOR_ORIENTATION, 90);
        info.put(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
                new StreamConfigurationMap(new Size[]{new Size(1920, 1080), new Size(1440, 1080)}));
        cm.characteristics.put("0", info);
        activity.cameraManager = cm;
        CameraLink link = prepare(activity);
        LocalSocket socket = new LocalSocket();
        Object client = CameraLinkTestSupport.newClient(socket, false, false);
        CameraLinkTestSupport.set(link, "current", client);
        CameraLinkTestSupport.clearLog();
        CameraLinkTestSupport.invokeOpen(link, client);
        CameraLinkTestSupport.assertLog("open CameraAccessException");
    }
}
