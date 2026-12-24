// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.os.Build;

/** HOST MOCK: when insert accepts dates, readback returns DATE_TAKEN/ADDED/MODIFIED/SIZE. */
public final class MediaStoreReadbackDateTest {
    public static void main(String[] args) {
        Build.VERSION.SDK_INT = 36;
        long capture = 1798108052373L;
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        MediaStoreTestResolver resolver = new MediaStoreTestResolver();
        resolver.ignoreInsertDateTaken = false;
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithResolver(jpeg, 43L, resolver,
                dedup, MediaStoreTestSupport.mainPortrait(capture));
        if (!r.ok) throw new AssertionError("mirror failed: " + r.reason);
        if (!resolver.scanPaths.isEmpty()) throw new AssertionError("scan fallback not needed");
        MediaStoreTestResolver.Row row = resolver.rows.get(r.uri);
        if (row.dateTaken != capture) throw new AssertionError("DATE_TAKEN=" + row.dateTaken);
        if (row.dateAdded != capture / 1000L || row.dateModified != capture / 1000L)
            throw new AssertionError("DATE_ADDED/MODIFIED wrong: " + row.dateAdded + "/" + row.dateModified);
        if (row.size != r.bytes || row.size <= 0) throw new AssertionError("SIZE mismatch");
        if (row.pending != 0) throw new AssertionError("IS_PENDING not 0");
        if (!row.name.startsWith("IMG_20261224_182732_373")) throw new AssertionError("name=" + row.name);
        System.out.println("MediaStoreReadbackDateTest: PASS");
    }
}
