// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

/** HOST MOCK: main camera portrait capture -> EXIF 6 on Gallery copy, 3072x4096 display. */
public final class MainCameraPortraitTest {
    public static void main(String[] args) throws Exception {
        long capture = 1798108052373L;
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithSink(jpeg, 310L, sink, dedup,
                MediaStoreTestSupport.mainPortrait(capture));
        if (!r.ok) throw new AssertionError("mirror failed: " + r.reason);
        byte[] gallery = sink.rows.get(r.uri).bytes;
        ExifInterface exif = MediaStoreTestSupport.exif(gallery);
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != ExifInterface.ORIENTATION_ROTATE_90)
            throw new AssertionError("EXIF orientation=" + exif.getAttribute(ExifInterface.TAG_ORIENTATION));
        int[] raw = CameraGallery.jpegDimensions(gallery);
        int[] shown = CameraExifMetadata.displayedSize(raw[0], raw[1],
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1));
        if (raw[0] != 4096 || raw[1] != 3072) throw new AssertionError("raw dims wrong");
        if (shown[0] != 3072 || shown[1] != 4096 || shown[1] <= shown[0])
            throw new AssertionError("portrait display dims=" + shown[0] + "x" + shown[1]);
        System.out.println("MainCameraPortraitTest: PASS");
    }
}
