// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

/** HOST MOCK: front camera uses mirror EXIF values (2/4/5/7), never a hard-coded 3. */
public final class FrontCameraMirrorTest {
    public static void main(String[] args) throws Exception {
        int a = CameraExifMetadata.orientationForCapture(0, 270,
                CameraExifMetadata.LENS_FACING_FRONT, 0, 0);
        if (a != ExifInterface.ORIENTATION_TRANSPOSE)
            throw new AssertionError("front portrait expected 5 got " + a);
        int b = CameraExifMetadata.orientationForCapture(0, 270,
                CameraExifMetadata.LENS_FACING_FRONT, 90, 0);
        if (b != ExifInterface.ORIENTATION_FLIP_HORIZONTAL)
            throw new AssertionError("front landscape expected 2 got " + b);
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.CaptureMetadata front = new CameraGallery.CaptureMetadata(
                1798108052373L, 270, CameraExifMetadata.LENS_FACING_FRONT, 0, 0);
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithSink(jpeg, 312L, sink, dedup, front);
        if (!r.ok || r.galleryOrientation != 5) throw new AssertionError("result orientation=" + r.galleryOrientation);
        ExifInterface exif = MediaStoreTestSupport.exif(sink.rows.get(r.uri).bytes);
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != 5)
            throw new AssertionError("EXIF front orientation=" + exif.getAttribute(ExifInterface.TAG_ORIENTATION));
        if (CameraExifMetadata.orientationForCapture(ExifInterface.ORIENTATION_ROTATE_180, 270,
                CameraExifMetadata.LENS_FACING_FRONT, 0, 0) != 3)
            throw new AssertionError("explicit HAL orientation 3 must not be rewritten");
        System.out.println("FrontCameraMirrorTest: PASS");
    }
}
