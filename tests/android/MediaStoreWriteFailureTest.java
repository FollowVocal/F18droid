// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class MediaStoreWriteFailureTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 4);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        sink.failWrite = 1;
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 4L, 0, true, sink, dedup, 1700000003000L);
        if (r.ok || !r.reason.contains("save_failed")) throw new AssertionError("write failure must fail");
        if (!sink.rows.isEmpty() || sink.deleted.size() != 1)
            throw new AssertionError("incomplete MediaStore item must be deleted");
        // Invalid JPEG is rejected before any insert.
        GalleryTestSupport.FakeSink inv = new GalleryTestSupport.FakeSink();
        CameraGallery.Result b = GalleryTestSupport.mirror(new byte[]{1, 2, 3, 4}, 5L, 0, true, inv,
                new GalleryTestSupport.FakeDedup(), 1700000004000L);
        if (b.ok || !"invalid_jpeg".equals(b.reason) || inv.inserts != 0)
            throw new AssertionError("invalid JPEG must not reach MediaStore");
        System.out.println("MediaStoreWriteFailureTest: PASS");
    }
}
