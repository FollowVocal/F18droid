// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class MediaStoreDuplicateCaptureTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 5);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result first = GalleryTestSupport.mirror(jpeg, 55L, 0, true, sink, dedup, 1700000005000L);
        if (!first.ok) throw new AssertionError("first capture failed");
        CameraGallery.Result replay = GalleryTestSupport.mirror(jpeg, 55L, 0, true, sink, dedup, 1700000006000L);
        if (!replay.skipped || !"duplicate_capture".equals(replay.reason))
            throw new AssertionError("same captureId must be deduplicated");
        if (sink.inserts != 1 || sink.committedCount() != 1)
            throw new AssertionError("duplicate capture inserted twice");
        // Same JPEG bytes with a new capture timestamp is a distinct new photo.
        CameraGallery.Result second = GalleryTestSupport.mirror(jpeg, 56L, 0, true, sink, dedup, 1700000007000L);
        if (!second.ok || sink.inserts != 2 || sink.committedCount() != 2)
            throw new AssertionError("new capture was wrongly deduplicated");
        if (first.captureId.equals(second.captureId)) throw new AssertionError("captureIds collided");
        System.out.println("MediaStoreDuplicateCaptureTest: PASS");
    }
}
