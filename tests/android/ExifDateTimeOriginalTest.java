// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

import java.util.Arrays;
import java.util.TimeZone;

/** HOST MOCK EXIF: Gallery copy uses the real capture wall clock for DateTime/Original/Digitized. */
public final class ExifDateTimeOriginalTest {
    public static void main(String[] args) throws Exception {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            long capture = 1798108052373L; // 2026-12-24 18:27:32.373 +08:00
            byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
            byte[] original = jpeg.clone();
            GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
            GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
            CameraGallery.Result r = MediaStoreTestSupport.mirrorWithSink(jpeg, 88L, sink, dedup,
                    MediaStoreTestSupport.mainPortrait(capture));
            if (!r.ok) throw new AssertionError("mirror failed: " + r.reason);
            ExifInterface exif = MediaStoreTestSupport.exif(sink.rows.get(r.uri).bytes);
            for (String tag : new String[]{ExifInterface.TAG_DATETIME,
                    ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED}) {
                if (!"2026:12:24 18:27:32".equals(exif.getAttribute(tag)))
                    throw new AssertionError(tag + "=" + exif.getAttribute(tag));
            }
            if (!"IMG_20261224_182732_373_F18droid.jpg".equals(r.displayName))
                throw new AssertionError("displayName not capture time: " + r.displayName);
            if (!Arrays.equals(original, jpeg)) throw new AssertionError("original JPEG mutated");
            if (r.galleryOrientation != ExifInterface.ORIENTATION_ROTATE_90)
                throw new AssertionError("main portrait orientation=" + r.galleryOrientation);
            System.out.println("ExifDateTimeOriginalTest: PASS");
        } finally {
            TimeZone.setDefault(previous);
        }
    }
}
