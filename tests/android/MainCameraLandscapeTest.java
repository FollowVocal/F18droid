// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

/** HOST MOCK: main camera landscape capture (device rotated 90) -> EXIF 1, 4096x3072 display. */
public final class MainCameraLandscapeTest {
    public static void main(String[] args) throws Exception {
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithSink(jpeg, 311L, sink, dedup,
                MediaStoreTestSupport.mainLandscape(1798108052373L));
        if (!r.ok) throw new AssertionError("mirror failed: " + r.reason);
        byte[] gallery = sink.rows.get(r.uri).bytes;
        ExifInterface exif = MediaStoreTestSupport.exif(gallery);
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != ExifInterface.ORIENTATION_NORMAL)
            throw new AssertionError("orientation=" + exif.getAttribute(ExifInterface.TAG_ORIENTATION));
        int[] raw = CameraGallery.jpegDimensions(gallery);
        int[] shown = CameraExifMetadata.displayedSize(raw[0], raw[1],
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1));
        if (shown[0] != 4096 || shown[1] != 3072 || shown[0] <= shown[1])
            throw new AssertionError("landscape display dims=" + shown[0] + "x" + shown[1]);
        System.out.println("MainCameraLandscapeTest: PASS");
    }
}
