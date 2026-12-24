// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.util.Arrays;

/** HOST MOCK: Guest/source JPEG stays intact and Gallery copy preserves SOI/EOI + pixel bytes. */
public final class OriginalJpegIntegrityTest {
    public static void main(String[] args) throws Exception {
        byte[] jpeg = GalleryTestSupport.jpeg(2048, 11);
        byte[] original = jpeg.clone();
        String originalHash = CameraGallery.sha256(jpeg);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = CameraGallery.mirrorJpeg(jpeg, 107L, 90, true, sink, dedup,
                1700000070000L, null);
        if (!r.ok) throw new AssertionError("mirror failed");
        if (!Arrays.equals(original, jpeg) || !originalHash.equals(CameraGallery.sha256(jpeg)))
            throw new AssertionError("source JPEG mutated");
        byte[] gallery = sink.rows.get(r.uri).bytes;
        if (!CameraGallery.isValidJpeg(gallery)) throw new AssertionError("gallery JPEG invalid");
        int marker = MediaStoreExifPreservationTest.indexOf(gallery, "\nF18EXIF\n".getBytes("ISO-8859-1"));
        if (marker != original.length - 2) throw new AssertionError("pixel payload changed");
        if ((gallery[0] & 0xFF) != 0xFF || (gallery[1] & 0xFF) != 0xD8)
            throw new AssertionError("SOI missing");
        if ((gallery[gallery.length - 2] & 0xFF) != 0xFF || (gallery[gallery.length - 1] & 0xFF) != 0xD9)
            throw new AssertionError("EOI missing");
        System.out.println("OriginalJpegIntegrityTest: PASS");
    }
}
