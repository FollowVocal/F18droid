// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

/** HOST MOCK: EXIF Orientation 6 = rotate 90 CW, swaps display dimensions. */
public final class ExifOrientationSixTest {
    public static void main(String[] args) throws Exception {
        if (CameraExifMetadata.orientationFromRotation(90, false) != 6)
            throw new AssertionError("90 -> not 6");
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        byte[] gallery = CameraGallery.applyGuestDeviceMetadata(null, jpeg, "iPhone 14", "18.6.2",
                1798108052373L, 6, 4096, 3072);
        ExifInterface exif = MediaStoreTestSupport.exif(gallery);
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != 6)
            throw new AssertionError("EXIF=" + exif.getAttribute(ExifInterface.TAG_ORIENTATION));
        int[] shown = CameraExifMetadata.displayedSize(4096, 3072, 6);
        if (shown[0] != 3072 || shown[1] != 4096) throw new AssertionError("display size");
        System.out.println("ExifOrientationSixTest: PASS");
    }
}
