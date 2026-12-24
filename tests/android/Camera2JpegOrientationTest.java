// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

import java.util.Arrays;

/** HOST MOCK: raw Camera2 JPEG (Orientation 0/1) gets orientation from sensor/display; existing 2..8 preserved. */
public final class Camera2JpegOrientationTest {
    public static void main(String[] args) {
        // OPPO DEV-A 10.11 evidence: sensor=90, back, portrait display rotation=0, raw EXIF 0.
        int orientation = CameraExifMetadata.orientationForCapture(0, 90,
                CameraExifMetadata.LENS_FACING_BACK, 0, 0);
        if (orientation != ExifInterface.ORIENTATION_ROTATE_90)
            throw new AssertionError("main portrait orientation=" + orientation);
        // A HAL-provided non-normal orientation already describes the image; do not double rotate.
        if (CameraExifMetadata.orientationForCapture(ExifInterface.ORIENTATION_ROTATE_90, 90,
                CameraExifMetadata.LENS_FACING_BACK, 0, 0) != 6)
            throw new AssertionError("existing orientation changed");
        if (CameraExifMetadata.orientationForCapture(ExifInterface.ORIENTATION_ROTATE_270, 0,
                CameraExifMetadata.LENS_FACING_BACK, 90, 0) != 8)
            throw new AssertionError("existing orientation 8 changed");
        // A scaler rotation baked into pixels must not be applied again in EXIF.
        if (CameraExifMetadata.orientationForCapture(0, 90,
                CameraExifMetadata.LENS_FACING_BACK, 0, 90) != 1)
            throw new AssertionError("pixel rotation not removed");
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        byte[] original = jpeg.clone();
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithSink(jpeg, 301L, sink, dedup,
                MediaStoreTestSupport.mainPortrait(1798108052373L));
        if (!r.ok || r.galleryOrientation != 6) throw new AssertionError("mirror orientation=" + r.galleryOrientation);
        if (!Arrays.equals(original, jpeg)) throw new AssertionError("source JPEG mutated");
        int[] dims = CameraGallery.jpegDimensions(sink.rows.get(r.uri).bytes);
        if (dims[0] != 4096 || dims[1] != 3072) throw new AssertionError("Gallery JPEG SOF changed");
        System.out.println("Camera2JpegOrientationTest: PASS");
    }
}
