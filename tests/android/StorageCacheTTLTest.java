// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import static dev.idroid.panel.StorageTestSupport.*;

/** Cache TTL remains 60 seconds: hit inside TTL, miss after TTL. */
public final class StorageCacheTTLTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            e.file("cache/a.bin", 4096, 41);
            StorageManager.Report r = e.scan();
            StorageManager.CACHE.invalidate();
            String fp = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.put(fp, r);
            long stored = StorageManager.CACHE.storedAt();
            check("TTL constant is 60 seconds", StorageManager.CACHE_TTL_MS == 60_000L);
            check("hit immediately after store", StorageManager.CACHE.get(fp, stored) == r);
            check("hit just before TTL expires",
                    StorageManager.CACHE.get(fp, stored + StorageManager.CACHE_TTL_MS - 1L) == r);
            check("miss just after TTL expires",
                    StorageManager.CACHE.get(fp, stored + StorageManager.CACHE_TTL_MS + 1L) == null);
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCacheTTLTest.class);
    }
}
