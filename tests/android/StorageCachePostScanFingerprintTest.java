// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;

import static dev.idroid.panel.StorageTestSupport.*;

/** Scan completion must recompute the fingerprint and reject caching if stable data changed mid-scan. */
public final class StorageCachePostScanFingerprintTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            e.file("files/ios18/device-identity.applied", 64, 31);
            final AtomicBoolean injected = new AtomicBoolean();
            StorageManager.Options o = e.options();
            o.listener = new StorageManager.ProgressListener() {
                @Override public void onProgress(StorageManager.Progress p) {
                    if (injected.compareAndSet(false, true)) {
                        try {
                            e.file("files/ios18/.ikernel-shm", 4096, 32);
                            e.file("files/ios18/cellular-state", 128, 33);
                            e.home.setLastModified(System.currentTimeMillis() + 5000L);
                        } catch (Exception ex) { throw new RuntimeException(ex); }
                    }
                }
            };
            String start1 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.Report r1 = e.scan(o);
            String end1 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.invalidate();
            check("scan completed", r1.complete && !r1.cancelled);
            check("fingerprint recomputed at end matches when only runtime noise changed", start1.equals(end1));
            check("post-scan store succeeds for runtime noise", StorageManager.cacheCompletedScan(start1, end1, r1));
            check("post-scan cached report is reusable", StorageManager.CACHE.get(end1, System.currentTimeMillis()) == r1);

            final AtomicBoolean stableInjected = new AtomicBoolean();
            StorageManager.Options o2 = e.options();
            o2.listener = new StorageManager.ProgressListener() {
                @Override public void onProgress(StorageManager.Progress p) {
                    if (stableInjected.compareAndSet(false, true)) {
                        try {
                            e.file("files/ios18/stable-config.json", 64, 34);
                        } catch (Exception ex) { throw new RuntimeException(ex); }
                    }
                }
            };
            StorageManager.CACHE.invalidate();
            String start2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.Report r2 = e.scan(o2);
            String end2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("stable change during scan changes post-scan fingerprint", !start2.equals(end2));
            check("post-scan store rejected when stable data changed", !StorageManager.cacheCompletedScan(start2, end2, r2));
            check("no cache entry after stable mid-scan change", StorageManager.CACHE.get(end2, System.currentTimeMillis()) == null);

            String src = new String(Files.readAllBytes(Paths.get("app/src/dev/idroid/panel/StorageActivity.java")),
                    java.nio.charset.StandardCharsets.UTF_8);
            check("activity recomputes fingerprint after scan",
                    src.contains("String endFp = StorageManager.fingerprint(app)")
                            && src.contains("StorageManager.cacheCompletedScan(startFp, endFp, r)"));
            check("activity no longer stores start-time key directly", !src.contains("CACHE.put(fp, r)"));
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCachePostScanFingerprintTest.class);
    }
}
