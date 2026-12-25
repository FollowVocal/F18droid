// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

/** Guest runtime churn (home mtime, .ikernel-shm, cellular-state, sockets, gpu logs) is noise. */
public final class StorageCacheGuestRuntimeNoiseTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            e.file("files/ios18/device-identity.applied", 128, 11);
            StorageManager.Report r = e.scan();
            check("baseline scan complete", r.complete && r.unknownCount == 0);
            String fp1 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.invalidate();
            StorageManager.CACHE.put(fp1, r);

            // Simulate an active Guest: these writes happen during the 40s scan and also touch home mtime.
            e.file("files/ios18/.ikernel-shm", 4096, 12);
            e.file("files/ios18/cellular-state", 256, 13);
            e.file("files/ios18/wifi.sock", 16, 14);
            e.file("files/ios18/panel.port", 32, 15);
            e.file("files/ios18/gpu/runtime.bin", 1024, 16);
            e.file("files/ios18/gpu-host.log", 512, 17);
            Files.write(new File(e.home, "cellular-state").toPath(), new byte[2048]);
            e.home.setLastModified(System.currentTimeMillis() + 10_000L);

            String fp2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("runtime noise does not change fingerprint", fp1.equals(fp2));
            check("runtime noise still hits existing cache", StorageManager.CACHE.get(fp2, System.currentTimeMillis()) == r);
            check("post-scan cache write allowed with runtime noise", StorageManager.cacheCompletedScan(fp1, fp2, r));
            check("cached report available after post-scan store", StorageManager.CACHE.get(fp2, System.currentTimeMillis()) == r);
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCacheGuestRuntimeNoiseTest.class);
    }
}
