// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.net.LocalSocket;
import android.util.Size;

public final class CameraLinkOpenTraceTest {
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

    public static void main(String[] args) throws Exception {
        // Selected camera path: open() logs selection, characteristics and openCamera call.
        Activity activity = new Activity();
        CameraManager cm = fakeManager();
        activity.cameraManager = cm;
        CameraLink link = CameraLinkTestSupport.newLink(activity);
        LocalSocket socket = new LocalSocket();
        Object client = CameraLinkTestSupport.newClient(socket, false, false);
        CameraLinkTestSupport.set(link, "current", client);
        CameraLinkTestSupport.clearLog();
        CameraLinkTestSupport.invokeOpen(link, client);
        if (cm.openCalls != 1 || !"0".equals(cm.openedId) || cm.lastCallback == null)
            throw new AssertionError("CameraManager.openCamera not called");
        CameraLinkTestSupport.assertLog("open enter front=false wide=false");
        CameraLinkTestSupport.assertLog("open selected request=BACK camera_id=0 lens_facing=1 sensor_orientation=90");
        CameraLinkTestSupport.assertLog("CameraManager.openCamera camera_id=0");
        CameraLinkTestSupport.assertLog("CameraManager.openCamera returned camera_id=0");
        CameraLinkTestSupport.assertNoLog("disconnect");

        // Manager missing path: remains a failure, only logs it explicitly.
        Activity none = new Activity();
        CameraLink noManagerLink = CameraLinkTestSupport.newLink(none);
        LocalSocket noManagerSocket = new LocalSocket();
        Object noManagerClient = CameraLinkTestSupport.newClient(noManagerSocket, false, false);
        CameraLinkTestSupport.set(noManagerLink, "current", noManagerClient);
        CameraLinkTestSupport.clearLog();
        CameraLinkTestSupport.invokeOpen(noManagerLink, noManagerClient);
        CameraLinkTestSupport.assertLog("open manager=null");
        CameraLinkTestSupport.assertLog("disconnect");
        System.out.println("CameraLinkOpenTraceTest: PASS");
    }
}
