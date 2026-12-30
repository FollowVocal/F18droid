// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.hardware.camera2.CameraCharacteristics;
import android.os.Build;
import android.util.Range;
import java.lang.reflect.Method;

public final class CameraZoomTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 30;
        CameraCharacteristics info = new CameraCharacteristics();
        info.put(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE, new Range<>(0.6f, 20.0f));
        Method resolve = CameraLink.class.getDeclaredMethod("resolveZoom",
                CameraCharacteristics.class, Float.class, CameraSelection.ZoomRequest.class);
        resolve.setAccessible(true);
        Float r1 = (Float) resolve.invoke(null, info, 1.0f, new CameraSelection.ZoomRequest(1.0f, true));
        Float r2 = (Float) resolve.invoke(null, info, 1.0f, new CameraSelection.ZoomRequest(2.0f, true));
        Float r3 = (Float) resolve.invoke(null, info, 1.0f, new CameraSelection.ZoomRequest(3.0f, true));
        Float r5 = (Float) resolve.invoke(null, info, 1.0f, new CameraSelection.ZoomRequest(5.0f, true));
        Float rback = (Float) resolve.invoke(null, info, 1.0f, new CameraSelection.ZoomRequest(1.0f, true));
        Float clamp = (Float) resolve.invoke(null, info, 1.0f, new CameraSelection.ZoomRequest(25.0f, true));
        if (r1 != 1.0f || r2 != 2.0f || r3 != 3.0f || r5 != 5.0f || rback != 1.0f)
            throw new AssertionError("zoom ratio sequence wrong");
        if (clamp != 20.0f) throw new AssertionError("zoom clamp failed: " + clamp);
        if (CameraSelection.maxGuestZoom(1.0f, 0.6f, 20.0f) != 20.0f)
            throw new AssertionError("guest max zoom mismatch");
        Float absoluteOnUltra = (Float) resolve.invoke(null, info, 0.6f,
                new CameraSelection.ZoomRequest(5.0f, true));
        Float legacyOnUltra = (Float) resolve.invoke(null, info, 0.6f,
                new CameraSelection.ZoomRequest(5.0f, false));
        Float resetOnUltra = (Float) resolve.invoke(null, info, 0.6f, null);
        Float widestOnUltra = (Float) resolve.invoke(null, info, 0.6f,
                new CameraSelection.ZoomRequest(0.5f, true));
        if (absoluteOnUltra != 5.0f || legacyOnUltra != 3.0f || resetOnUltra != 0.6f
                || widestOnUltra != 0.6f)
            throw new AssertionError("absolute or legacy ultra-wide mapping is incorrect");
        System.out.println("CameraZoomTest: PASS");
    }
}
