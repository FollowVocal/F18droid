// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

/** HOST MOCK EXIF: UNDEFINED(0) normalizes to NORMAL(1); real orientation tags are preserved. */
public final class OrientationNormalizationTest {
    public static void main(String[] args) {
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_UNDEFINED, 0)
                != ExifInterface.ORIENTATION_NORMAL)
            throw new AssertionError("undefined/0 must normalize to NORMAL");
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_UNDEFINED, 90) != 6
                || CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_UNDEFINED, 180) != 3
                || CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_UNDEFINED, 270) != 8)
            throw new AssertionError("undefined rotation mapping wrong");
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_ROTATE_270, 0) != 8)
            throw new AssertionError("existing ROTATE_270 not preserved");
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_NORMAL, 0) != 1)
            throw new AssertionError("normal/0 wrong");
        System.out.println("OrientationNormalizationTest: PASS");
    }
}
