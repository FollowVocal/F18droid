// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import android.os.Build;

/** HOST MOCK OPPO: MediaStore orientation reads 0 while Gallery JPEG EXIF is 6; no update retries. */
public final class MediaStoreOrientationReadbackTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        long capture = 1798108052373L;
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        MediaStoreTestResolver resolver = new MediaStoreTestResolver();
        resolver.providerOrientation = 0;
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithResolver(jpeg, 320L, resolver,
                dedup, MediaStoreTestSupport.mainPortrait(capture));
        if (!r.ok) throw new AssertionError("mirror failed: " + r.reason);
        MediaStoreTestResolver.Row row = resolver.rows.get(r.uri);
        if (row.orientation != 0)
            throw new AssertionError("OPPO mock orientation column should read 0: " + row.orientation);
        ExifInterface exif = MediaStoreTestSupport.exif(row.bytes);
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != 6)
            throw new AssertionError("Gallery JPEG EXIF must remain 6");
        for (MediaStoreTestResolver.UpdateCall call : resolver.updates) {
            if (call.values.containsKey(android.provider.MediaStore.Images.Media.ORIENTATION))
                throw new AssertionError("must not update deprecated ORIENTATION column");
        }
        int[] shown = CameraExifMetadata.displayedSize(4096, 3072, 6);
        if (shown[0] != 3072 || shown[1] != 4096) throw new AssertionError("display model not portrait");
        System.out.println("MediaStoreOrientationReadbackTest: PASS");
    }
}
