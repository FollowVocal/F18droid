// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.util.Arrays;

/** HOST MOCK EXIF: front camera rotation=180 -> Orientation 3 with pixels untouched. */
public final class FrontCameraOrientationTest {
    public static void main(String[] args) throws Exception {
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 4);
        byte[] original = jpeg.clone();
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 104L, 180, true, sink, dedup, 1700000040000L);
        if (!r.ok || r.galleryOrientation != ExifInterface.ORIENTATION_ROTATE_180)
            throw new AssertionError("front orientation=" + r.galleryOrientation);
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(sink.rows.get(r.uri).bytes));
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != 3)
            throw new AssertionError("EXIF orientation not 3");
        if (!Arrays.equals(original, jpeg)) throw new AssertionError("source JPEG rotated/mutated");
        int marker = MediaStoreExifPreservationTest.indexOf(sink.rows.get(r.uri).bytes,
                "\nF18EXIF\n".getBytes("ISO-8859-1"));
        if (marker != original.length - 2) throw new AssertionError("front pixels changed");
        System.out.println("FrontCameraOrientationTest: PASS");
    }
}
