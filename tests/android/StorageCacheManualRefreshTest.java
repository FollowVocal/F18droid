// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static dev.idroid.panel.StorageTestSupport.*;

/** Manual refresh must invalidate the cache and start a new scan. */
public final class StorageCacheManualRefreshTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            e.file("cache/a.bin", 4096, 51);
            StorageManager.Report r1 = e.scan();
            String fp = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.invalidate();
            StorageManager.CACHE.put(fp, r1);
            check("seed cache hit before refresh", StorageManager.CACHE.get(fp, System.currentTimeMillis()) == r1);
            // Same operations performed by the refresh button handler.
            StorageManager.CACHE.invalidate();
            check("manual refresh invalidates cache", StorageManager.CACHE.get(fp, System.currentTimeMillis()) == null);
            StorageManager.Options o = e.options();
            o.nowMillis = 1_800_000_123_000L;
            StorageManager.Report r2 = e.scan(o);
            check("rescan produces a new sample time", r2.sampleTimeMillis != r1.sampleTimeMillis);

            String src = new String(Files.readAllBytes(Paths.get("app/src/dev/idroid/panel/StorageActivity.java")),
                    StandardCharsets.UTF_8);
            int idx = src.indexOf("R.string.storage_refresh");
            check("refresh row exists", idx >= 0);
            int handler = src.indexOf("StorageManager.CACHE.invalidate()", idx);
            int scan = src.indexOf("startScan()", idx);
            check("refresh handler invalidates then rescans",
                    idx >= 0 && handler > idx && scan > handler
                            && handler - idx < 800 && scan - handler < 120);
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCacheManualRefreshTest.class);
    }
}
