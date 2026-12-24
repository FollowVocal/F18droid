// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class MediaStoreInsertTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 1);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 1L, 0, true, sink, dedup, 1700000000123L);
        if (!r.ok) throw new AssertionError("insert failed: " + r.reason);
        GalleryTestSupport.Row row = sink.rows.get(r.uri);
        if (!"DCIM/Camera/F18droid".equals(row.path)) throw new AssertionError("bad relative path " + row.path);
        if (!"image/jpeg".equals(row.mime)) throw new AssertionError("bad mime " + row.mime);
        if (!row.name.startsWith("IMG_") || !row.name.endsWith("_F18droid.jpg"))
            throw new AssertionError("bad display name " + row.name);
        if (row.date != 1700000000123L) throw new AssertionError("DATE_TAKEN mismatch");
        // Existing user photos are never touched by this path.
        if (!sink.deleted.isEmpty()) throw new AssertionError("unexpected delete on success");
        System.out.println("MediaStoreInsertTest: PASS");
    }
}
