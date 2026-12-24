// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class ZoomRatioTest {
    public static void main(String[] args) {
        float[] guest = {1.0f, 2.0f, 3.0f, 5.0f, 1.0f};
        float[] wantMain = {1.0f, 2.0f, 3.0f, 5.0f, 1.0f};
        for (int i = 0; i < guest.length; i++) {
            float got = CameraSelection.effectiveZoomRatio(null, guest[i], 0.6f, 20.0f);
            if (Math.abs(got - wantMain[i]) > 1e-4f)
                throw new AssertionError("main zoom " + guest[i] + " got " + got);
            float wide = CameraSelection.effectiveZoomRatio(0.6f, guest[i], 0.6f, 20.0f);
            float wantWide = 0.6f * wantMain[i];
            if (Math.abs(wide - wantWide) > 1e-4f)
                throw new AssertionError("wide zoom " + guest[i] + " got " + wide + " want " + wantWide);
        }
        if (CameraSelection.effectiveZoomRatio(null, -1.0f, 0.6f, 20.0f) != null)
            throw new AssertionError("negative guest zoom must not produce ratio");
        if (Math.abs(CameraSelection.maxGuestZoom(1.0f, 0.6f, 20.0f) - 20.0f) > 1e-4f)
            throw new AssertionError("max guest zoom wrong");
        System.out.println("ZoomRatioTest: PASS");
    }
}
