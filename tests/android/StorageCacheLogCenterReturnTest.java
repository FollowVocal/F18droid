// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static dev.idroid.panel.StorageTestSupport.*;

/** Returning from LogCenter must invalidate the cache and force a fresh scan. */
public final class StorageCacheLogCenterReturnTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            e.file("files/logs/old.log", 512, 61);
            StorageManager.Report r1 = e.scan();
            String fp = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.invalidate();
            StorageManager.CACHE.put(fp, r1);
            check("cache populated before LogCenter", StorageManager.CACHE.get(fp, System.currentTimeMillis()) == r1);

            // LogCenter may delete logs; the return path must not reuse pre-LogCenter data.
            StorageManager.CACHE.invalidate();
            e.file("cache/log-probe.bin", 1024, 62);
            String fp2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("cache is empty after LogCenter return", StorageManager.CACHE.get(fp2, System.currentTimeMillis()) == null);
            StorageManager.Options o = e.options();
            o.nowMillis = 1_800_000_456_000L;
            StorageManager.Report r2 = e.scan(o);
            check("LogCenter return rescan gets fresh sample", r2.sampleTimeMillis != r1.sampleTimeMillis);

            String src = new String(Files.readAllBytes(Paths.get("app/src/dev/idroid/panel/StorageActivity.java")),
                    StandardCharsets.UTF_8);
            int ret = src.indexOf("if (requestCode == REQUEST_LOGS)");
            int inv = src.indexOf("StorageManager.CACHE.invalidate()", ret);
            int scan = src.indexOf("startScan()", inv);
            check("LogCenter result invalidates then rescans",
                    ret >= 0 && inv > ret && scan > inv && scan - inv < 120);
            check("LogCenter launched for result", src.contains("startActivityForResult(new Intent(this, LogCenterActivity.class), REQUEST_LOGS)"));
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCacheLogCenterReturnTest.class);
    }
}
