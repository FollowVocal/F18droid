// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** HOST MOCK EXIF: real exposure/ISO/WB/focal fields survive; no Apple lens/sensor fields invented. */
public final class ExifPreservationTest {
    public static void main(String[] args) throws Exception {
        byte[] base = GalleryTestSupport.jpeg(512, 8);
        // Simulate a Camera2 JPEG that already carries real capture tags.
        String trailer = "\nF18EXIF\nExposureTime=0.0125\nISOSpeedRatings=320\n"
                + "WhiteBalance=0\nFocalLength=4.2\n";
        byte[] jpeg = new byte[base.length - 2 + trailer.length() + 2];
        System.arraycopy(base, 0, jpeg, 0, base.length - 2);
        System.arraycopy(trailer.getBytes(StandardCharsets.ISO_8859_1), 0, jpeg, base.length - 2, trailer.length());
        jpeg[jpeg.length - 2] = (byte) 0xFF; jpeg[jpeg.length - 1] = (byte) 0xD9;
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 106L, 0, true, sink, dedup, 1700000060000L);
        byte[] out = sink.rows.get(r.uri).bytes;
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(out));
        if (!"0.0125".equals(exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME))
                || exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, -1) != 320
                || !"0".equals(exif.getAttribute(ExifInterface.TAG_WHITE_BALANCE))
                || !"4.2".equals(exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)))
            throw new AssertionError("real capture EXIF was not preserved");
        String text = new String(out, StandardCharsets.ISO_8859_1);
        if (text.contains("LensModel=") || text.contains("LensMake=") || text.contains("LensSerialNumber=")
                || text.contains("FNumber=") || text.contains("ProRAW"))
            throw new AssertionError("fabricated Apple/hardware field present");
        System.out.println("ExifPreservationTest: PASS");
    }
}
