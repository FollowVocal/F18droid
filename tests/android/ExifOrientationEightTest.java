// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

/** HOST MOCK: EXIF Orientation 8 = rotate 270 CW, swaps display dimensions. */
public final class ExifOrientationEightTest {
    public static void main(String[] args) throws Exception {
        if (CameraExifMetadata.orientationFromRotation(270, false) != 8)
            throw new AssertionError("270 -> not 8");
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        byte[] gallery = CameraGallery.applyGuestDeviceMetadata(null, jpeg, "iPhone 14", "18.6.2",
                1798108052373L, 8, 4096, 3072);
        ExifInterface exif = MediaStoreTestSupport.exif(gallery);
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != 8)
            throw new AssertionError("EXIF=" + exif.getAttribute(ExifInterface.TAG_ORIENTATION));
        int[] shown = CameraExifMetadata.displayedSize(4096, 3072, 8);
        if (shown[0] != 3072 || shown[1] != 4096) throw new AssertionError("display size");
        System.out.println("ExifOrientationEightTest: PASS");
    }
}
