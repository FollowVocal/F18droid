// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.idroid.panel.StorageTestSupport.*;

/** Cancelled scans must never be stored or served from the cache. */
public final class StorageCacheCancelledScanTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File a = e.file("cache/a.bin", 4 * 1024 * 1024, 71);
            Files.copy(a.toPath(), new File(e.cache, "b.bin").toPath());
            final AtomicInteger calls = new AtomicInteger();
            StorageManager.Options o = e.options();
            o.cancellation = new StorageManager.Cancellation() {
                @Override public boolean isCancelled() { return calls.incrementAndGet() >= 8; }
            };
            StorageManager.Report cancelled = e.scan(o);
            String fp = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.invalidate();
            check("cancelled scan is cancelled and incomplete", cancelled.cancelled && !cancelled.complete);
            check("cancelled report is not cacheable", !StorageManager.cacheable(cancelled));
            check("post-scan store rejects cancelled report",
                    !StorageManager.cacheCompletedScan(fp, fp, cancelled));
            StorageManager.CACHE.put(fp, cancelled);
            check("direct cache put rejects cancelled report",
                    StorageManager.CACHE.get(fp, System.currentTimeMillis()) == null);

            StorageManager.Report complete = e.scan();
            check("control scan completes", complete.complete && !complete.cancelled);
            check("complete scan can be cached", StorageManager.cacheCompletedScan(fp, fp, complete));
            check("complete cached report is returned", StorageManager.CACHE.get(fp, System.currentTimeMillis()) == complete);
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCacheCancelledScanTest.class);
    }
}
