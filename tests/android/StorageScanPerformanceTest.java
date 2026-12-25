package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageScanPerformanceTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            byte[] chunk = new byte[8 * 1024];
            for (int i = 0; i < chunk.length; i++) chunk[i] = (byte) i;
            for (int d = 0; d < 10; d++) {
                File dir = e.dir("cache/perf/d" + d);
                for (int i = 0; i < 52; i++) {
                    int idx = d * 52 + i;
                    try (FileOutputStream out = new FileOutputStream(new File(dir, String.format("f%04d.bin", idx)))) {
                        int pair = idx / 2; // adjacent pairs share content; 260 distinct byte patterns
                        chunk[0] = (byte) pair; chunk[1] = (byte) (pair >> 8);
                        chunk[chunk.length - 1] = (byte) (pair ^ 0x5a);
                        out.write(chunk);
                    }
                }
            }
            final AtomicInteger progress = new AtomicInteger();
            StorageManager.Options o = e.options();
            o.minDuplicateBytes = 4096L;
            o.listener = new StorageManager.ProgressListener() {
                @Override public void onProgress(StorageManager.Progress p) { progress.incrementAndGet(); }
            };
            long t0 = System.nanoTime();
            StorageManager.Report r = e.scan(o);
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            System.out.println("PERF_MS=" + ms);
            check("520 files scanned completely", r.complete && r.fileCount == 520);
            check("performance within host budget (<15s)", ms < 15_000);
            check("progress callback delivered", progress.get() > 0);
            check("cache duplicate groups detected", r.duplicates.size() == 260);
            check("streaming buffer fixed at 1 MiB", StorageManager.HASH_BUFFER_BYTES == 1024 * 1024);
            check("physical accounting default is not File.length alias",
                    r.note.startsWith("Physical = st_blocks * 512"));
            StorageManager.ScanCache cache = StorageManager.CACHE;
            cache.invalidate();
            String fp = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            cache.put(fp, r);
            long now = System.currentTimeMillis();
            check("cache returns report for same fingerprint", cache.get(fp, now) == r);
            check("cache expires after TTL", cache.get(fp, now + StorageManager.CACHE_TTL_MS + 1L) == null);
            new File(e.home, "new-file").delete();
            e.file("files/ios18/new-file", 1, 99);
            String fp2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("cache invalidated by file change fingerprint", !fp.equals(fp2));
            check("changed fingerprint misses old cache", cache.get(fp2, now) == null);
            cache.invalidate();
        }
        finish(StorageScanPerformanceTest.class);
    }
}
