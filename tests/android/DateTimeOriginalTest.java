// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** HOST MOCK EXIF: DateTimeOriginal/Digitized use the real capture wall clock. */
public final class DateTimeOriginalTest {
    public static void main(String[] args) throws Exception {
        long now = 1700000050000L;
        String expected = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(now));
        byte[] jpeg = GalleryTestSupport.jpeg(512, 3);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 105L, 0, true, sink, dedup, now);
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(sink.rows.get(r.uri).bytes));
        if (!expected.equals(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)))
            throw new AssertionError("DateTimeOriginal=" + exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
        if (!expected.equals(exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)))
            throw new AssertionError("DateTimeDigitized mismatch");
        System.out.println("DateTimeOriginalTest: PASS");
    }
}
