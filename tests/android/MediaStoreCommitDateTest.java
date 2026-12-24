// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.os.Build;
import android.provider.MediaStore;

import java.util.TimeZone;

/** HOST MOCK: commit only clears IS_PENDING; it never retries ignored DATE_TAKEN updates. */
public final class MediaStoreCommitDateTest {
    public static void main(String[] args) {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
        Build.VERSION.SDK_INT = 36;
        long capture = 1798108052373L;
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        MediaStoreTestResolver resolver = new MediaStoreTestResolver();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithResolver(jpeg, 42L, resolver,
                dedup, MediaStoreTestSupport.mainPortrait(capture));
        if (!r.ok) throw new AssertionError("mirror failed: " + r.reason);
        if (resolver.updates.size() != 1)
            throw new AssertionError("expected exactly one commit update, got " + resolver.updates.size());
        MediaStoreTestResolver.UpdateCall call = resolver.updates.get(0);
        if (call.values.containsKey(MediaStore.Images.Media.DATE_TAKEN)
                || call.values.containsKey(MediaStore.Images.Media.DATE_MODIFIED)
                || call.values.containsKey(MediaStore.Images.Media.DATE_ADDED))
            throw new AssertionError("commit mutated date columns: " + call.values.keySet());
        if (!Integer.valueOf(0).equals(call.values.get(MediaStore.Images.Media.IS_PENDING)))
            throw new AssertionError("commit did not clear IS_PENDING");
        if (resolver.scanPaths.size() != 1)
            throw new AssertionError("expected one public scan fallback, got " + resolver.scanPaths.size());
        MediaStoreTestResolver.Row row = resolver.rows.get(r.uri);
        if (row == null || row.pending != 0) throw new AssertionError("row not committed");
        // EXIF dates have one-second resolution; MediaScanner derives DATE_TAKEN to the second.
        if (row.dateTaken / 1000L != capture / 1000L || Math.abs(row.dateTaken - capture) > 999L)
            throw new AssertionError("scanner did not derive capture DATE_TAKEN: " + row.dateTaken);
        if (!row.path.endsWith("/DCIM/Camera/F18droid/" + row.name))
            throw new AssertionError("scanner path wrong: " + row.path);
        System.out.println("MediaStoreCommitDateTest: PASS");
        } finally { TimeZone.setDefault(previous); }
    }
}
