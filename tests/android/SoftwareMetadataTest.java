// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import java.io.ByteArrayInputStream;

/** HOST MOCK EXIF: Software comes from Device.version (F18droid iOS 18.6.2). */
public final class SoftwareMetadataTest {
    public static void main(String[] args) throws Exception {
        byte[] jpeg = GalleryTestSupport.jpeg(512, 2);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 103L, 0, true, sink, dedup, 1700000030000L);
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(sink.rows.get(r.uri).bytes));
        String sw = exif.getAttribute(ExifInterface.TAG_SOFTWARE);
        if (!"F18droid iOS 18.6.2".equals(sw)) throw new AssertionError("Software=" + sw);
        byte[] explicit = CameraGallery.applyGuestDeviceMetadata(null, jpeg, "iPhone 14", "18.6.2",
                1700000030000L, ExifInterface.ORIENTATION_NORMAL, 4032, 3024);
        ExifInterface ex = new ExifInterface(new ByteArrayInputStream(explicit));
        if (!"F18droid iOS 18.6.2".equals(ex.getAttribute(ExifInterface.TAG_SOFTWARE)))
            throw new AssertionError("explicit software mismatch");
        System.out.println("SoftwareMetadataTest: PASS");
    }
}
