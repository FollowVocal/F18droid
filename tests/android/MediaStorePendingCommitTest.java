// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class MediaStorePendingCommitTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 2);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 2L, 0, true, sink, dedup, 1700000001000L);
        if (!r.ok) throw new AssertionError("mirror failed");
        GalleryTestSupport.Row row = sink.rows.get(r.uri);
        if (row.pending != 0) throw new AssertionError("IS_PENDING must be 0 after commit");
        // A commit failure must delete the pending row and not remember captureId.
        GalleryTestSupport.FakeSink bad = new GalleryTestSupport.FakeSink();
        bad.failCommit = 1;
        GalleryTestSupport.FakeDedup badDedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result f = GalleryTestSupport.mirror(jpeg, 3L, 0, true, bad, badDedup, 1700000002000L);
        if (f.ok || !f.reason.contains("save_failed")) throw new AssertionError("commit failure not reported");
        if (!bad.rows.isEmpty() || bad.deleted.size() != 1)
            throw new AssertionError("failed pending row must be deleted");
        if (badDedup.seen(f.captureId)) throw new AssertionError("failed capture wrongly remembered");
        System.out.println("MediaStorePendingCommitTest: PASS");
    }
}
