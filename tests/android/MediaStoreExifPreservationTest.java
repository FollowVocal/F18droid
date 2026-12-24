// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.util.Arrays;

/** Gallery mirror copy may rewrite EXIF; the original Camera2 JPEG must stay byte-identical. */
public final class MediaStoreExifPreservationTest {
    public static void main(String[] args) throws Exception {
        byte[] jpeg = GalleryTestSupport.jpeg(2048, 6);
        byte[] original = jpeg.clone();
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 66L, 0, true, sink, dedup, 1700000008000L);
        if (!r.ok) throw new AssertionError("mirror failed");
        if (!Arrays.equals(original, jpeg))
            throw new AssertionError("original Camera2 JPEG buffer was mutated");
        byte[] written = sink.rows.get(r.uri).bytes;
        if (!CameraGallery.isValidJpeg(written)) throw new AssertionError("gallery copy not valid JPEG");
        if (!r.jpegSha256.equals(CameraGallery.sha256(original)))
            throw new AssertionError("original hash changed");
        if (r.jpegSha256.equals(r.gallerySha256))
            throw new AssertionError("gallery copy must differ by metadata");
        // Compressed pixel bytes before the synthetic trailer remain untouched.
        int marker = indexOf(written, "\nF18EXIF\n".getBytes("ISO-8859-1"));
        if (marker < 0) throw new AssertionError("metadata marker missing");
        if (marker != original.length - 2)
            throw new AssertionError("pixel bytes changed before metadata marker");
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(written));
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != ExifInterface.ORIENTATION_NORMAL)
            throw new AssertionError("orientation not normalized to 1");
        System.out.println("MediaStoreExifPreservationTest: PASS");
    }
    static int indexOf(byte[] hay, byte[] needle) {
        outer: for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }
}
