// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.os.Build;

/** HOST MOCK: commit failure removes the pending row, leaves no IS_PENDING=1, and allows retry. */
public final class PendingCommitRecoveryTest {
    public static void main(String[] args) {
        Build.VERSION.SDK_INT = 36;
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        MediaStoreTestResolver resolver = new MediaStoreTestResolver();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.CaptureMetadata meta = MediaStoreTestSupport.mainPortrait(1798108052373L);
        resolver.failUpdate = true;
        CameraGallery.Result failed = MediaStoreTestSupport.mirrorWithResolver(jpeg, 600L, resolver, dedup, meta);
        if (failed.ok || !failed.reason.contains("save_failed"))
            throw new AssertionError("commit failure not reported: " + failed.reason);
        if (!resolver.rows.isEmpty() || resolver.deleted.size() != 1)
            throw new AssertionError("pending row leaked after commit failure");
        if (dedup.seen(failed.captureId)) throw new AssertionError("failed capture wrongly deduplicated");
        // Recovery: the same capture succeeds later and leaves one committed row with IS_PENDING=0.
        resolver.failUpdate = false;
        CameraGallery.Result recovered = MediaStoreTestSupport.mirrorWithResolver(jpeg, 600L, resolver, dedup, meta);
        if (!recovered.ok) throw new AssertionError("retry failed: " + recovered.reason);
        if (resolver.rows.size() != 1) throw new AssertionError("unexpected duplicate after recovery");
        for (MediaStoreTestResolver.Row row : resolver.rows.values()) {
            if (row.pending != 0) throw new AssertionError("IS_PENDING=1 left behind");
        }
        // Write failure also cleans up.
        GalleryTestSupport.FakeSink bad = new GalleryTestSupport.FakeSink();
        bad.failWrite = 1;
        GalleryTestSupport.FakeDedup badDedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result writeFail = MediaStoreTestSupport.mirrorWithSink(jpeg, 601L, bad, badDedup, meta);
        if (writeFail.ok || !bad.rows.isEmpty()) throw new AssertionError("write failure cleanup missing");
        System.out.println("PendingCommitRecoveryTest: PASS");
    }
}
