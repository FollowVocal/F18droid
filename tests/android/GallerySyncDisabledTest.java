// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

public final class GallerySyncDisabledTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(1024, 8);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result off = GalleryTestSupport.mirror(jpeg, 88L, 0, false, sink, dedup, 1700000010000L);
        if (!off.skipped || !"sync_disabled".equals(off.reason)) throw new AssertionError("switch off must skip");
        if (sink.inserts != 0 || !sink.rows.isEmpty()) throw new AssertionError("switch off still wrote MediaStore");
        // Re-enabling handles only new captures, not a replay of the old one.
        CameraGallery.Result on = GalleryTestSupport.mirror(jpeg, 88L, 0, true, sink, dedup, 1700000011000L);
        if (!on.ok) throw new AssertionError("re-enabled sync did not save new capture");
        if (sink.inserts != 1) throw new AssertionError("unexpected insert count");
        System.out.println("GallerySyncDisabledTest: PASS");
    }
}
