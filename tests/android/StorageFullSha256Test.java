package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.Locale;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageFullSha256Test {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File a = e.file("cache/a.bin", 1024 * 1024, 31);
            File b = new File(e.cache, "b.bin");
            java.nio.file.Files.copy(a.toPath(), b.toPath());
            File c = new File(e.cache, "c.bin");
            java.nio.file.Files.copy(a.toPath(), c.toPath());
            try (RandomAccessFile raf = new RandomAccessFile(c, "rw")) {
                raf.seek(500_000); raf.write(0x00 ^ 0x55);
            }
            StorageManager.Report r = e.scan();
            check("identical pair detected, middle-difference file excluded", r.duplicates.size() == 1
                    && r.duplicates.get(0).copies.size() == 2);
            check("sha256 is 64 lowercase hex", !r.duplicates.isEmpty()
                    && r.duplicates.get(0).sha256.matches("[0-9a-f]{64}"));
            String expected = hex(MessageDigest.getInstance("SHA-256").digest(
                    java.nio.file.Files.readAllBytes(a.toPath())));
            check("complete file sha256 matches reference", !r.duplicates.isEmpty()
                    && r.duplicates.get(0).sha256.equals(expected));
            check("stream buffer <= 1 MiB", StorageManager.HASH_BUFFER_BYTES <= 1024 * 1024);

            File manyDir = e.dir("cache/many");
            byte[] small = new byte[4096];
            for (int i = 0; i < small.length; i++) small[i] = (byte) (i * 7 + 3);
            for (int i = 0; i < 92; i++) {
                try (FileOutputStream out = new FileOutputStream(new File(manyDir, String.format("f%03d.bin", i)))) {
                    out.write(small);
                }
            }
            StorageManager.Report rMany = e.scan();
            boolean found92 = false;
            for (StorageManager.DuplicateGroup g : rMany.duplicates) {
                if (g.copies.size() == 92) found92 = true;
            }
            check("no 80-file cap: all 92 candidates hashed and grouped", found92);
        }
        // Small files below the configured threshold are not SHA-scanned and never called duplicates.
        try (Env e2 = new Env()) {
            e2.file("cache/s1.bin", 100, 41);
            e2.file("cache/s2.bin", 100, 42);
            StorageManager.Options o = e2.options();
            o.minDuplicateBytes = 1024 * 1024;
            StorageManager.Report r = e2.scan(o);
            check("small same-size files not classified as duplicates", r.duplicates.isEmpty());
            check("small similar files reported as unverified candidates", r.smallSameSizeFiles >= 2);
        }
        finish(StorageFullSha256Test.class);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }
}
