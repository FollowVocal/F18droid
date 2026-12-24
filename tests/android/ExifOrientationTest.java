// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

public final class ExifOrientationTest {
    public static void main(String[] args) {
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_NORMAL, 0) != 1)
            throw new AssertionError("0 deg must stay normal");
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_NORMAL, 90) != 6)
            throw new AssertionError("90 deg must tag EXIF rotate 90");
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_NORMAL, 180) != 3)
            throw new AssertionError("180 deg must tag EXIF rotate 180");
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_NORMAL, 270) != 8)
            throw new AssertionError("270 deg must tag EXIF rotate 270");
        if (CameraGallery.galleryOrientation(ExifInterface.ORIENTATION_ROTATE_90, 180) != 6)
            throw new AssertionError("existing non-normal EXIF must be preserved");
        byte[] jpeg = GalleryTestSupport.jpeg(128, 3);
        ExifInterface.nextOrientation = ExifInterface.ORIENTATION_ROTATE_270;
        if (CameraGallery.exifOrientation(jpeg) != ExifInterface.ORIENTATION_ROTATE_270)
            throw new AssertionError("EXIF read mismatch");
        ExifInterface.nextOrientation = ExifInterface.ORIENTATION_NORMAL;
        System.out.println("ExifOrientationTest: PASS");
    }
}
