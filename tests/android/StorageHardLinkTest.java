package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageHardLinkTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File a = e.file("cache/a.bin", 256 * 1024, 7);
            e.file("cache/other.bin", 128 * 1024, 8);
            StorageManager.Report before = e.scan();
            long filePhysical = e.stat.lstat(a).physicalBytes;
            File b = new File(e.cache, "b.bin");
            Files.createLink(b.toPath(), a.toPath());
            StorageManager.Report after = e.scan();
            StorageManager.Item ia = e.find(after, "cache/a.bin");
            StorageManager.Item ib = e.find(after, "cache/b.bin");
            check("hard link fixture has nlink=2", e.stat.lstat(a).linkCount == 2L);
            check("both hard link paths are visible", ia != null && ib != null);
            check("same inode for hard links", ia != null && ib != null && ia.inode == ib.inode
                    && ia.device == ib.device);
            check("hard link item records link count", ia != null && ia.linkCount == 2L);
            check("file count counts directory entries", after.fileCount == before.fileCount + 1);
            check("physical counted once (total unchanged apart from dir block <= 4096)",
                    after.physicalBytes <= before.physicalBytes + 4096L);
            check("not double-counted as two file blocks", after.physicalBytes < before.physicalBytes
                    + 2 * filePhysical - 4096L);
            check("hard link group detected", after.hardLinks.size() == 1);
            check("group has two paths", !after.hardLinks.isEmpty()
                    && after.hardLinks.get(0).links.size() == 2);
            check("group physical equals one inode allocation", !after.hardLinks.isEmpty()
                    && after.hardLinks.get(0).physicalBytes == filePhysical);
            check("deduped bytes explains avoided double count", !after.hardLinks.isEmpty()
                    && after.hardLinks.get(0).dedupedBytes() == filePhysical);
            check("hard links are not independent duplicates", after.duplicates.isEmpty());
            check("hard link total is not reclaimable", after.theoreticalReclaimable == 0L);
        }
        finish(StorageHardLinkTest.class);
    }
}
