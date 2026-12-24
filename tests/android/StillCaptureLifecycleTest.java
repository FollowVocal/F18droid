// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class StillCaptureLifecycleTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(2048, 9);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result r = GalleryTestSupport.mirror(jpeg, 100L, 0, true, sink, dedup, 1700000000000L);
        if (!r.ok || !r.reason.equals("ok")) throw new AssertionError("mirror failed: " + r.reason);
        if (sink.inserts != 1 || sink.writes != 1 || sink.verifies != 1 || sink.commits != 1)
            throw new AssertionError("unexpected lifecycle counts");
        GalleryTestSupport.Row row = sink.rows.get(r.uri);
        if (row == null || !row.committed || row.pending != 0)
            throw new AssertionError("commit state wrong");
        if (r.captureId == null || !r.captureId.startsWith("cap-100-"))
            throw new AssertionError("captureId not unique/stable: " + r.captureId);
        if (!dedup.seen(r.captureId)) throw new AssertionError("captureId not remembered");
        System.out.println("StillCaptureLifecycleTest: PASS");
    }
}
