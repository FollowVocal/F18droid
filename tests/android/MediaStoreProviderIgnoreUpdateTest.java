// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.os.Build;
import android.provider.MediaStore;

/** HOST MOCK OPPO behavior: update(DATE_TAKEN/DATE_MODIFIED) is ignored, photo is still kept. */
public final class MediaStoreProviderIgnoreUpdateTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        long capture = 1800000123456L;
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        MediaStoreTestResolver resolver = new MediaStoreTestResolver();
        resolver.ignoreInsertDateTaken = true;
        resolver.scanPopulatesDate = false; // worst case: even scanner cannot persist DATE_TAKEN
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithResolver(jpeg, 44L, resolver,
                dedup, MediaStoreTestSupport.mainPortrait(capture));
        if (!r.ok) throw new AssertionError("photo must still save despite ignored DATE_TAKEN");
        for (MediaStoreTestResolver.UpdateCall call : resolver.updates) {
            if (call.values.containsKey(MediaStore.Images.Media.DATE_TAKEN)
                    || call.values.containsKey(MediaStore.Images.Media.DATE_MODIFIED))
                throw new AssertionError("retried ignored date update: " + call.values.keySet());
        }
        MediaStoreTestResolver.Row row = resolver.rows.get(r.uri);
        if (row == null) throw new AssertionError("committed photo deleted");
        if (row.dateTaken != -1) throw new AssertionError("mock should still read -1");
        if (row.dateAdded != capture / 1000L || row.dateModified != capture / 1000L)
            throw new AssertionError("DATE_ADDED/MODIFIED should still be capture time");
        if (resolver.scanPaths.size() != 1) throw new AssertionError("scan not attempted once");
        // EXIF remains correct even when the provider column cannot persist.
        android.media.ExifInterface exif = MediaStoreTestSupport.exif(row.bytes);
        if (exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 0) != 6)
            throw new AssertionError("EXIF orientation lost");
        String stamp = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL);
        if (stamp == null || !stamp.matches("\\d{4}:\\d{2}:\\d{2} \\d{2}:\\d{2}:\\d{2}"))
            throw new AssertionError("EXIF date invalid: " + stamp);
        System.out.println("MediaStoreProviderIgnoreUpdateTest: PASS");
    }
}
