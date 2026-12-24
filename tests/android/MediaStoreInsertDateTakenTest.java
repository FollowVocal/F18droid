// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.os.Build;
import android.provider.MediaStore;

/** HOST MOCK: DATE_TAKEN is supplied in the insert ContentValues before the JPEG is written. */
public final class MediaStoreInsertDateTakenTest {
    public static void main(String[] args) {
        Build.VERSION.SDK_INT = 36;
        long capture = 1798108052373L;
        MediaStoreTestResolver resolver = new MediaStoreTestResolver();
        CameraGallery.MediaStoreSink sink = new CameraGallery.MediaStoreSink(
                MediaStoreTestSupport.context(resolver), resolver::scan);
        String uri = sink.insertPending("IMG_20261224_182732_373_F18droid.jpg",
                CameraGallery.RELATIVE_PATH, CameraGallery.MIME_TYPE, capture);
        if (uri == null) throw new AssertionError("insert failed");
        if (resolver.inserts.size() != 1) throw new AssertionError("insert call count");
        Object inserted = resolver.inserts.get(0).get(MediaStore.Images.Media.DATE_TAKEN);
        if (!Long.valueOf(capture).equals(inserted))
            throw new AssertionError("insert DATE_TAKEN=" + inserted);
        if (!Long.valueOf(capture / 1000L).equals(
                resolver.inserts.get(0).get(MediaStore.Images.Media.DATE_ADDED)))
            throw new AssertionError("insert DATE_ADDED wrong");
        if (!Integer.valueOf(1).equals(resolver.inserts.get(0).get(MediaStore.Images.Media.IS_PENDING)))
            throw new AssertionError("insert IS_PENDING wrong");
        System.out.println("MediaStoreInsertDateTakenTest: PASS");
    }
}
