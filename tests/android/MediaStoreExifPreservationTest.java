// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;

public final class MediaStoreExifPreservationTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(2048, 6);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 66L, 0, true, sink, dedup, 1700000008000L);
        if (!r.ok) throw new AssertionError("mirror failed");
        if (!r.jpegSha256.equals(r.gallerySha256))
            throw new AssertionError("rotation=0 must preserve original JPEG bytes exactly");
        byte[] written = sink.rows.get(r.uri).bytes;
        if (!java.util.Arrays.equals(jpeg, written))
            throw new AssertionError("stored bytes differ from original Camera2 JPEG");
        if (r.originalOrientation != ExifInterface.ORIENTATION_NORMAL)
            throw new AssertionError("orientation read failed");
        System.out.println("MediaStoreExifPreservationTest: PASS");
    }
}
