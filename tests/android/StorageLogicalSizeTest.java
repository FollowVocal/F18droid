package dev.idroid.panel;

import java.io.File;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageLogicalSizeTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File a = e.file("files/other/a.bin", 7000, 1);
            File b = e.file("files/other/b.bin", 13000, 2);
            File c = e.file("files/other/c.bin", 21000, 3);
            StorageManager.Report r1 = e.scan();
            StorageManager.Item ia = e.find(r1, "files/other/a.bin");
            check("logical size from st_size", ia != null && ia.logicalBytes == 7000L);
            check("report logical includes all three files", r1.logicalBytes >= 41000L);
            check("file count is regular entries", r1.fileCount >= 3);
            check("largest contains regular file", r1.largest.size() >= 3);

            FileOutputStream0.write(a, new byte[] {1, 2, 3});
            check("file deleted", b.delete());
            StorageManager.Report r2 = e.scan();
            check("re-scan file count drops after delete", r2.fileCount == r1.fileCount - 1);
            long expected = r1.logicalBytes - 13000L - 6997L;
            check("re-scan logical total drops after delete+rewrite",
                    Math.abs(r2.logicalBytes - expected) <= 8192L && r2.logicalBytes < r1.logicalBytes);
            check("re-scan no longer lists deleted file", e.find(r2, "files/other/b.bin") == null);
            check("changed file keeps logical 3 after rewrite", e.find(r2, "files/other/a.bin").logicalBytes == 3L);
            check("remaining file logical intact", e.find(r2, "files/other/c.bin").logicalBytes == 21000L);
        }
        finish(StorageLogicalSizeTest.class);
    }
    static final class FileOutputStream0 {
        static void write(File f, byte[] data) throws Exception {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) { out.write(data); }
        }
    }
}
