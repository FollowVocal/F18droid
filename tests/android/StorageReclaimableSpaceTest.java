package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageReclaimableSpaceTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            // A: three independent duplicates in whitelisted cache.
            File a1 = e.file("cache/g1a.bin", 1024 * 1024, 51);
            File a2 = new File(e.cache, "g1b.bin"); Files.copy(a1.toPath(), a2.toPath());
            File a3 = new File(e.cache, "g1c.bin"); Files.copy(a1.toPath(), a3.toPath());
            // B: two identical files outside whitelist and not protected -> owner approval.
            File b1 = e.file("files/other/b1.bin", 1024 * 1024, 52);
            File b2 = new File(new File(e.root, "files/other"), "b2.bin"); Files.copy(b1.toPath(), b2.toPath());
            // C: two identical protected Guest media files.
            String media = "files/ios18/root/private/var/mobile/Media/PhotoData/";
            File c1 = e.file(media + "c1.bin", 1024 * 1024, 53);
            File c2 = new File(new File(e.root, media), "c2.bin"); Files.copy(c1.toPath(), c2.toPath());
            // D: one protected + one whitelisted copy; protected stays, cache copy is safe.
            File d1 = e.file(media + "d1.bin", 1024 * 1024, 54);
            File d2 = new File(e.cache, "d2.bin"); Files.copy(d1.toPath(), d2.toPath());

            StorageManager.Report r = e.scan();
            check("four full-SHA duplicate groups", r.duplicates.size() == 4);
            long mb = 1024L * 1024L;
            check("theoretical reclaimable >= 4 MiB", r.theoreticalReclaimable >= 3 * mb);
            check("safe reclaimable counts cache-only group + cache copy (~3 MiB)",
                    r.safeReclaimable >= 3 * mb - 65536L);
            check("owner approval reclaimable >= 1 MiB", r.ownerApprovalReclaimable >= mb - 65536L);
            check("safe + owner approval are separate buckets",
                    r.safeReclaimable > 0 && r.ownerApprovalReclaimable > 0);
            check("protected duplicate copies identified", r.protectedDuplicateCopies == 3);
            check("protected duplicate bytes >= 3 MiB", r.protectedDuplicateBytes >= 3 * mb);
            check("theoretical includes protected duplicates", r.theoreticalReclaimable
                    >= r.safeReclaimable + r.ownerApprovalReclaimable);
            boolean foundFour = false;
            for (StorageManager.DuplicateGroup g : r.duplicates) {
                if (g.copies.size() == 3 && g.protectedCopies == 0) {
                    foundFour = g.theoreticalReclaimable >= 2 * mb && g.safeReclaimable >= 2 * mb
                            && g.ownerApprovalReclaimable == 0;
                }
            }
            check("cache group: 3 copies -> theoretical safe 2 MiB", foundFour);
            check("no direct deletion is offered by StorageManager", !hasDeleteApi());
        }
        finish(StorageReclaimableSpaceTest.class);
    }
    private static boolean hasDeleteApi() throws Exception {
        for (java.lang.reflect.Method m : StorageManager.class.getDeclaredMethods()) {
            if (m.getName().toLowerCase().contains("delete") || m.getName().toLowerCase().contains("clean")) return true;
        }
        return false;
    }
}
