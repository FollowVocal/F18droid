// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.util.Arrays;

/** HOST MOCK EXIF: Gallery copy carries Apple / iPhone 14 from the D27 Device table. */
public final class GuestDeviceMakeModelTest {
    public static void main(String[] args) throws Exception {
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 5);
        byte[] original = jpeg.clone();
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 101L, 0, true, sink, dedup, 1700000010000L);
        if (!r.ok) throw new AssertionError("mirror failed");
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(sink.rows.get(r.uri).bytes));
        if (!"Apple".equals(exif.getAttribute(ExifInterface.TAG_MAKE)))
            throw new AssertionError("Make=" + exif.getAttribute(ExifInterface.TAG_MAKE));
        if (!"iPhone 14".equals(exif.getAttribute(ExifInterface.TAG_MODEL)))
            throw new AssertionError("Model=" + exif.getAttribute(ExifInterface.TAG_MODEL));
        if (!Arrays.equals(original, jpeg)) throw new AssertionError("original JPEG mutated");
        System.out.println("GuestDeviceMakeModelTest: PASS");
    }
}
