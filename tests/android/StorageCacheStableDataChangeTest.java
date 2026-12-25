// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

/** Stable configs, camera provider files, disk images, DCIM and root top-level changes must invalidate. */
public final class StorageCacheStableDataChangeTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            e.file("files/ios18/device-identity.applied", 64, 21);
            e.file("files/ios18/camera-info.plist", 64, 22);
            e.file("files/camera-provider/profile.bin", 128, 23);
            e.file("files/ios18/disks/disk0s1", 512, 24);
            StorageManager.Report r = e.scan();
            String fp0 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.invalidate();
            StorageManager.CACHE.put(fp0, r);

            e.file("files/ios18/TCC-after.db", 64, 25);
            String fp1 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("new stable home config changes fingerprint", !fp0.equals(fp1));
            check("stable change misses old cache", StorageManager.CACHE.get(fp1, System.currentTimeMillis()) == null);

            File provider = e.file("files/camera-provider/profile.bin", 256, 26);
            Files.write(provider.toPath(), new byte[300]);
            String fp2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("camera-provider change changes fingerprint", !fp1.equals(fp2));

            File disk = new File(e.home, "disks/disk0s1");
            Files.write(disk.toPath(), new byte[1024]);
            String fp3 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("disks change changes fingerprint", !fp2.equals(fp3));

            e.file("files/ios18/root/private/var/mobile/Media/DCIM/100APPLE/IMG_0001.JPG", 256, 27);
            String fp4 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("DCIM media change changes fingerprint", !fp3.equals(fp4));

            e.file("files/ios18/root/new-top-level-entry", 8, 28);
            String fp5 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("formal Guest root entry change changes fingerprint", !fp4.equals(fp5));
            StorageManager.CACHE.invalidate();
        }
        finish(StorageCacheStableDataChangeTest.class);
    }
}
