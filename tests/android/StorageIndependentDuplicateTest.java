package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageIndependentDuplicateTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File a = e.file("cache/a.bin", 512 * 1024, 11);
            File b = new File(e.cache, "b.bin");
            Files.copy(a.toPath(), b.toPath());
            e.file("cache/c.bin", 512 * 1024, 12);
            e.file("cache/d.bin", 512 * 1024, 13);
            StorageManager.Report r = e.scan();
            check("one independent duplicate group", r.duplicates.size() == 1);
            StorageManager.DuplicateGroup g = r.duplicates.isEmpty() ? null : r.duplicates.get(0);
            check("two copies in group", g != null && g.copies.size() == 2);
            check("copies have different inodes", g != null && g.copies.size() == 2
                    && g.copies.get(0).inode != g.copies.get(1).inode);
            check("same logical size", g != null && g.copies.get(0).logicalBytes
                    == g.copies.get(1).logicalBytes);
            check("complete sha256 length 64", g != null && g.sha256.length() == 64);
            check("same-size different-content pair not merged", g != null
                    && !g.copies.get(0).path.endsWith("c.bin")
                    && !g.copies.get(0).path.endsWith("d.bin"));
            long physicalOne = e.stat.lstat(a).physicalBytes;
            check("theoretical reclaimable is one copy's blocks", g != null
                    && g.theoreticalReclaimable > physicalOne - 65536L
                    && g.theoreticalReclaimable <= physicalOne + 65536L);
            check("safe reclaimable > 0 for cache whitelist", r.safeReclaimable > 0L);
            check("owner approval not needed inside whitelist", r.ownerApprovalReclaimable == 0L);
            check("no hard links", r.hardLinks.isEmpty());
            check("duplicate copies are separate inodes not hardlinks",
                    g != null && g.copies.get(0).linkCount == 1L && g.copies.get(1).linkCount == 1L);
        }
        finish(StorageIndependentDuplicateTest.class);
    }
}
