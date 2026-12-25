package dev.idroid.panel;

import java.io.File;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageSparseFileTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            final long giB = 1024L * 1024L * 1024L;
            final long logical = 128L * giB;
            File disk = e.sparse("files/ios18/disks/disk0s1", logical);
            File copy = e.sparse("cache/sparse-copy.bin", logical);
            StorageManager.Report r = e.scan();
            StorageManager.Item it = e.find(r, "disks/disk0s1");
            check("disk0s1 logical is 128 GiB", it != null && it.logicalBytes == logical);
            check("disk0s1 physical < 1 MiB (real st_blocks)", it != null
                    && it.physicalBytes > 0 && it.physicalBytes < 1024L * 1024L);
            check("disk0s1 sparse = max(0, logical - physical)", it != null
                    && it.sparseBytes == Math.max(0L, it.logicalBytes - it.physicalBytes));
            check("sparse bytes are ~128 GiB", it != null && it.sparseBytes > logical - 1024L * 1024L);
            check("report does not show 128 GiB as actual physical", r.physicalBytes < 4L * 1024L * 1024L);
            check("report sparse total >= disk0s1 sparse", r.sparseBytes >= it.sparseBytes);
            check("two sparse files are not auto-classified as duplicates", r.duplicates.isEmpty());
            check("sparse files skipped from duplicate detection", r.sparseSkippedDuplicates == 2);
            check("bytes() uses MiB/GiB not logical GB", StorageManager.bytes(4L * 1024 * 1024).contains("MiB")
                    && StorageManager.bytes(logical).contains("GiB"));
            check("disk image details captured", r.diskImages.size() >= 1 && r.diskImages.get(0).path.endsWith("disks/disk0s1"));
            check("label says sparse saving is estimate, not reclaimable",
                    StorageManager.bytes(it.sparseBytes).length() > 0
                            && r.note.contains("not reclaimable"));
        }
        finish(StorageSparseFileTest.class);
    }
}
