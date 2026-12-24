// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class MediaStoreGalleryVisibilityTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(4096, 7);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 77L, 0, true, sink, dedup, 1700000009000L);
        if (!r.ok) throw new AssertionError("mirror failed");
        GalleryTestSupport.Row row = sink.rows.get(r.uri);
        if (row == null || !row.committed) throw new AssertionError("photo not committed/visible");
        if (row.bytes == null || row.bytes.length <= 0 || !CameraGallery.isValidJpeg(row.bytes))
            throw new AssertionError("visible photo is empty or not decodable JPEG");
        if (!row.path.startsWith("DCIM/Camera/")) throw new AssertionError("not in DCIM/Camera");
        System.out.println("MediaStoreGalleryVisibilityTest: PASS");
    }
}
