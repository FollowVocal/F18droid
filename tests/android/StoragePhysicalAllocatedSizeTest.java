package dev.idroid.panel;

import java.io.File;
import java.util.List;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StoragePhysicalAllocatedSizeTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File dense = e.file("cache/dense.bin", 512 * 1024, 1);
            File sparse = e.sparse("files/ios18/disks/disk0s1", 8L * 1024 * 1024);
            StorageManager.Report r = e.scan();
            StorageManager.Item denseItem = e.find(r, "cache/dense.bin");
            StorageManager.Item sparseItem = e.find(r, "disks/disk0s1");
            check("dense item found", denseItem != null);
            check("sparse disk item found", sparseItem != null);
            long denseStat = e.stat.lstat(dense).physicalBytes;
            long sparseStat = e.stat.lstat(sparse).physicalBytes;
            check("physical uses st_blocks*512 (dense)", denseItem != null && denseItem.physicalBytes == denseStat);
            check("physical uses st_blocks*512 (sparse)", sparseItem != null && sparseItem.physicalBytes == sparseStat);
            check("dense physical is not logical-only approximation", denseStat >= 512L * 1024);
            check("sparse physical is far below 8 MiB", sparseStat > 0 && sparseStat < 1024L * 1024);
            check("report physical is far below logical due to sparse", r.physicalBytes < r.logicalBytes);
            check("large file list holds disk image", r.diskImages.size() > 0
                    && r.diskImages.get(0).path.endsWith("disks/disk0s1"));
            check("physicalKnown true", denseItem != null && denseItem.physicalKnown);
            check("category guest disk", sparseItem != null
                    && sparseItem.category == StorageManager.Category.GUEST_DISK);
            List<StorageManager.Item> largest = r.largest;
            check("largest sorted by physical, not logical", largest.isEmpty()
                    || largest.get(0).physicalBytes >= (largest.size() > 1 ? largest.get(1).physicalBytes : 0));
        }
        finish(StoragePhysicalAllocatedSizeTest.class);
    }
}
