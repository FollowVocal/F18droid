// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

import java.util.TimeZone;

/** HOST MOCK EXIF: local time and explicit UTC offset are consistent for multiple zones. */
public final class ExifOffsetTimeTest {
    public static void main(String[] args) throws Exception {
        long capture = 1798108052373L; // 2026-12-24 10:27:32.373 UTC
        TimeZone shanghai = TimeZone.getTimeZone("Asia/Shanghai");
        TimeZone newYork = TimeZone.getTimeZone("America/New_York");
        TimeZone utc = TimeZone.getTimeZone("UTC");
        if (!"+08:00".equals(CameraExifMetadata.offsetString(capture, shanghai))
                || !"-05:00".equals(CameraExifMetadata.offsetString(capture, newYork))
                || !"+00:00".equals(CameraExifMetadata.offsetString(capture, utc)))
            throw new AssertionError("offset formatting wrong");
        if (!"2026:12:24 18:27:32".equals(CameraExifMetadata.localTimestamp(capture, shanghai))
                || !"2026:12:24 05:27:32".equals(CameraExifMetadata.localTimestamp(capture, newYork)))
            throw new AssertionError("local timestamp conversion wrong");
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        byte[] gallery = CameraGallery.applyGuestDeviceMetadata(null, jpeg, "iPhone 14", "18.6.2",
                capture, ExifInterface.ORIENTATION_ROTATE_90, 4096, 3072, newYork);
        ExifInterface exif = MediaStoreTestSupport.exif(gallery);
        if (!"2026:12:24 05:27:32".equals(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)))
            throw new AssertionError("NY DateTimeOriginal=" + exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
        for (String tag : new String[]{ExifInterface.TAG_OFFSET_TIME,
                ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED}) {
            if (!"-05:00".equals(exif.getAttribute(tag)))
                throw new AssertionError(tag + "=" + exif.getAttribute(tag));
        }
        // Never write a raw epoch into an EXIF date string.
        if (exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).contains("1798108052"))
            throw new AssertionError("epoch leaked into EXIF date");
        System.out.println("ExifOffsetTimeTest: PASS");
    }
}
