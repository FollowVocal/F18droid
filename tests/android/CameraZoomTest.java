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
                CameraCharacteristics.class, Float.class, Float.class);
        resolve.setAccessible(true);
        Float r1 = (Float) resolve.invoke(null, info, 1.0f, 1.0f);
        Float r2 = (Float) resolve.invoke(null, info, 1.0f, 2.0f);
        Float r3 = (Float) resolve.invoke(null, info, 1.0f, 3.0f);
        Float r5 = (Float) resolve.invoke(null, info, 1.0f, 5.0f);
        Float rback = (Float) resolve.invoke(null, info, 1.0f, 1.0f);
        Float clamp = (Float) resolve.invoke(null, info, 1.0f, 25.0f);
        if (r1 != 1.0f || r2 != 2.0f || r3 != 3.0f || r5 != 5.0f || rback != 1.0f)
            throw new AssertionError("zoom ratio sequence wrong");
        if (clamp != 20.0f) throw new AssertionError("zoom clamp failed: " + clamp);
        if (CameraSelection.maxGuestZoom(1.0f, 0.6f, 20.0f) != 20.0f)
            throw new AssertionError("guest max zoom mismatch");
        System.out.println("CameraZoomTest: PASS");
    }
}
