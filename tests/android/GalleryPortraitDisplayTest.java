// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

/** HOST MOCK (EXIF display model): Gallery renders main portrait photo as 3072x4096. */
public final class GalleryPortraitDisplayTest {
    public static void main(String[] args) throws Exception {
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = MediaStoreTestSupport.mirrorWithSink(jpeg, 330L, sink, dedup,
                MediaStoreTestSupport.mainPortrait(1798108052373L));
        if (!r.ok) throw new AssertionError("mirror failed");
        byte[] gallery = sink.rows.get(r.uri).bytes;
        ExifInterface exif = MediaStoreTestSupport.exif(gallery);
        int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
        int[] raw = CameraGallery.jpegDimensions(gallery);
        int[] shown = CameraExifMetadata.displayedSize(raw[0], raw[1], orientation);
        if (orientation != 6 || shown[0] != 3072 || shown[1] != 4096)
            throw new AssertionError("portrait render=" + shown[0] + "x" + shown[1]
                    + " orientation=" + orientation);
        System.out.println("GalleryPortraitDisplayTest: PASS");
    }
}
