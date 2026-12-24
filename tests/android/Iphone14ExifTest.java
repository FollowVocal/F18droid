// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** HOST MOCK EXIF: D27 identity is iPhone 14, never OPPO or another iPhone model. */
public final class Iphone14ExifTest {
    public static void main(String[] args) throws Exception {
        if (!"iPhone 14".equals(Device.current(null).name)) throw new AssertionError("D27 name changed");
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 9);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 102L, 0, true, sink, dedup, 1700000020000L);
        byte[] out = sink.rows.get(r.uri).bytes;
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(out));
        String model = exif.getAttribute(ExifInterface.TAG_MODEL);
        String make = exif.getAttribute(ExifInterface.TAG_MAKE);
        if (!"Apple".equals(make) || !"iPhone 14".equals(model))
            throw new AssertionError("identity=" + make + "/" + model);
        String text = new String(out, StandardCharsets.ISO_8859_1);
        if (text.contains("OPPO") || text.contains("Find X10")) throw new AssertionError("OPPO leaked");
        if (model.contains("Pro") || model.contains("16")) throw new AssertionError("wrong iPhone model");
        System.out.println("Iphone14ExifTest: PASS");
    }
}
