// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ImageReader;
import android.net.LocalSocket;
import android.util.Size;

public final class Camera2ErrorTraceTest {
    public static void main(String[] args) throws Exception {
        Activity activity = new Activity();
        CameraManager cm = new CameraManager();
        cm.ids.add("0");
        CameraCharacteristics info = new CameraCharacteristics();
        info.put(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK);
        info.put(CameraCharacteristics.SENSOR_ORIENTATION, 0);
        info.put(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
                new StreamConfigurationMap(new Size[]{new Size(1920, 1080)}));
        cm.characteristics.put("0", info);
        activity.cameraManager = cm;

        CameraLink link = CameraLinkTestSupport.newLink(activity);
        LocalSocket socket = new LocalSocket();
        Object client = CameraLinkTestSupport.newClient(socket, false, false);
        CameraLinkTestSupport.set(link, "current", client);
        CameraLinkTestSupport.clearLog();
        CameraLinkTestSupport.invokeOpen(link, client);

        // CameraDevice.onError raw code is recorded; upstream recovery keeps the guest socket
        // and schedules a retry instead of cutting iOS's stream.
        CameraDevice device = new CameraDevice("0");
        cm.lastCallback.onError(device, 3);
        CameraLinkTestSupport.assertLog("CameraDevice.onError id=0 error=3");
        CameraLinkTestSupport.assertNoLog("disconnect");
        if (device.closeCount != 1) throw new AssertionError("error path did not close device");
        if (!Boolean.TRUE.equals(CameraLinkTestSupport.get(link, "lost")))
            throw new AssertionError("error path did not schedule recovery");
        if (((Integer) CameraLinkTestSupport.get(link, "retries")) != 1)
            throw new AssertionError("error path did not count retry");

        // CameraDevice.onDisconnected is separately observable.
        CameraDevice other = new CameraDevice("0");
        cm.lastCallback.onDisconnected(other);
        CameraLinkTestSupport.assertLog("CameraDevice.onDisconnected id=0");

        // Session configured -> setRepeatingRequest success trace.
        CameraLinkTestSupport.set(link, "camera", device);
        CameraLinkTestSupport.set(link, "reader", new ImageReader());
        CameraLinkTestSupport.clearLog();
        CameraLinkTestSupport.invokeConfigureSession(link, client);
        CameraCaptureSession.StateCallback sessionCb = device.lastSessionCallback;
        if (sessionCb == null) throw new AssertionError("createCaptureSession not called");
        CameraCaptureSession session = new CameraCaptureSession();
        sessionCb.onConfigured(session);
        CameraLinkTestSupport.assertLog("session create camera_id=0");
        CameraLinkTestSupport.assertLog("session onConfigured camera_id=0");
        CameraLinkTestSupport.assertLog("setRepeatingRequest start camera_id=0");
        CameraLinkTestSupport.assertLog("setRepeatingRequest result=ok camera_id=0");
        if (session.repeatCalls != 1) throw new AssertionError("setRepeatingRequest not called");
        if (socket.getOutputStreamSize() < 16) throw new AssertionError("dimensions handshake not written");

        // Session configure failure -> retryPreviewOnly -> disconnect (no still reader).
        CameraLinkTestSupport.clearLog();
        sessionCb.onConfigureFailed(session);
        CameraLinkTestSupport.assertLog("session onConfigureFailed camera_id=0");
        CameraLinkTestSupport.assertLog("preview retryPreviewOnly has_still=false");
        CameraLinkTestSupport.assertLog("disconnect");
        System.out.println("Camera2ErrorTraceTest: PASS");
    }
}
