// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static dev.idroid.panel.StorageTestSupport.*;

/** Incomplete / UNKNOWN scans must not be presented or cached as complete results. */
public final class StorageCacheIncompleteScanTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            e.file("cache/denied/secret.bin", 4096, 81);
            java.io.File denied = e.dir("cache/denied");
            chmod000(denied);
            try {
                StorageManager.Report incomplete = e.scan();
                String fp = StorageManager.fingerprintFiles(e.root, e.files, e.home);
                StorageManager.CACHE.invalidate();
                check("scan has UNKNOWN entries", incomplete.unknownCount > 0);
                check("UNKNOWN scan is incomplete but not cancelled",
                        !incomplete.complete && !incomplete.cancelled);
                check("incomplete report is not cacheable", !StorageManager.cacheable(incomplete));
                check("post-scan store rejects incomplete report",
                        !StorageManager.cacheCompletedScan(fp, fp, incomplete));
                StorageManager.CACHE.put(fp, incomplete);
                check("direct cache put rejects incomplete report",
                        StorageManager.CACHE.get(fp, System.currentTimeMillis()) == null);
            } finally {
                chmod700(denied);
            }
            StorageManager.Report complete = e.scan();
            String fp2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("permission-restored scan is complete", complete.complete && complete.unknownCount == 0);
            check("only complete scan can be cached", StorageManager.cacheCompletedScan(fp2, fp2, complete));
            check("complete cache hit works", StorageManager.CACHE.get(fp2, System.currentTimeMillis()) == complete);

            String src = new String(Files.readAllBytes(Paths.get("app/src/dev/idroid/panel/StorageActivity.java")),
                    StandardCharsets.UTF_8);
            check("UNKNOWN warning rendering retained", src.contains("r.unknownCount > 0")
                    && src.contains("storage_unknown_warning"));
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCacheIncompleteScanTest.class);
    }
}
