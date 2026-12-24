// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.os.Build;

/** HOST MOCK: same captureId/JPEG+timestamp inserts once and scans once; new timestamp inserts once more. */
public final class GalleryDuplicateCaptureTest {
    public static void main(String[] args) {
        Build.VERSION.SDK_INT = 36;
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        MediaStoreTestResolver resolver = new MediaStoreTestResolver();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.CaptureMetadata meta = MediaStoreTestSupport.mainPortrait(1798108052373L);
        CameraGallery.Result first = MediaStoreTestSupport.mirrorWithResolver(jpeg, 500L, resolver, dedup, meta);
        CameraGallery.Result replay = MediaStoreTestSupport.mirrorWithResolver(jpeg, 500L, resolver, dedup, meta);
        if (!first.ok || !replay.skipped || !"duplicate_capture".equals(replay.reason))
            throw new AssertionError("duplicate capture not skipped: " + replay.reason);
        if (resolver.inserts.size() != 1 || resolver.rows.size() != 1 || resolver.scanPaths.size() != 1)
            throw new AssertionError("duplicate insert/scan happened");
        CameraGallery.Result next = MediaStoreTestSupport.mirrorWithResolver(jpeg, 501L, resolver, dedup, meta);
        if (!next.ok || resolver.inserts.size() != 2 || resolver.rows.size() != 2)
            throw new AssertionError("separate capture timestamp not saved");
        if (first.captureId.equals(next.captureId)) throw new AssertionError("captureId collision");
        System.out.println("GalleryDuplicateCaptureTest: PASS");
    }
}
