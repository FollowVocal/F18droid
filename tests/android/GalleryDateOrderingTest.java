// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TimeZone;

/** HOST MOCK: Gallery timeline order follows EXIF-derived DATE_TAKEN, not commit order. */
public final class GalleryDateOrderingTest {
    public static void main(String[] args) {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            long earlier = 1798107600000L; // 18:20:00
            long later = 1798108052373L;   // 18:27:32
            byte[] jpegA = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
            byte[] jpegB = GalleryTestSupport.jpeg(4096, 99);
            MediaStoreTestResolver resolver = new MediaStoreTestResolver();
            GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
            // Commit the later capture first; the timeline must still put the earlier capture first.
            CameraGallery.Result rb = MediaStoreTestSupport.mirrorWithResolver(jpegB, 200L, resolver,
                    dedup, MediaStoreTestSupport.mainPortrait(later));
            CameraGallery.Result ra = MediaStoreTestSupport.mirrorWithResolver(jpegA, 100L, resolver,
                    dedup, MediaStoreTestSupport.mainPortrait(earlier));
            if (!ra.ok || !rb.ok) throw new AssertionError("mirror failed");
            List<MediaStoreTestResolver.Row> rows = new ArrayList<>(resolver.rows.values());
            Collections.sort(rows, new Comparator<MediaStoreTestResolver.Row>() {
                @Override public int compare(MediaStoreTestResolver.Row a, MediaStoreTestResolver.Row b) {
                    return Long.compare(a.dateTaken, b.dateTaken);
                }
            });
            if (Math.abs(rows.get(0).dateTaken - earlier) > 999L
                    || rows.get(1).dateTaken / 1000L != later / 1000L)
                throw new AssertionError("timeline order wrong: " + rows.get(0).dateTaken
                        + "," + rows.get(1).dateTaken);
            if (!rows.get(0).name.startsWith("IMG_20261224_182000") || rows.get(1).dateTaken <= rows.get(0).dateTaken)
                throw new AssertionError("capture names/order wrong");
            System.out.println("GalleryDateOrderingTest: PASS");
        } finally {
            TimeZone.setDefault(previous);
        }
    }
}
