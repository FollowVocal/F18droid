package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageScanCancellationTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File a = e.file("cache/a.bin", 4 * 1024 * 1024, 91);
            File b = new File(e.cache, "b.bin");
            Files.copy(a.toPath(), b.toPath());
            final AtomicInteger calls = new AtomicInteger();
            StorageManager.Options o = e.options();
            o.cancellation = new StorageManager.Cancellation() {
                @Override public boolean isCancelled() { return calls.incrementAndGet() >= 8; }
            };
            long t0 = System.nanoTime();
            StorageManager.Report r = e.scan(o);
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            check("cancellation flag observed", r.cancelled);
            check("cancelled report is not complete", !r.complete);
            check("cancelled scan returns promptly", ms < 5000);
            check("cancelled scan does not claim duplicate groups", r.duplicates.isEmpty());
            check("cancellation called multiple times", calls.get() >= 8);
            check("no file deleted by cancelled scan", a.exists() && b.exists());
            StorageManager.Report full = e.scan();
            check("control scan without cancellation completes", full.complete && !full.cancelled);
            check("control scan finds the duplicate pair", full.duplicates.size() == 1);
            check("cancelled scan does not claim success", r.note.contains("Physical"));
        }
        finish(StorageScanCancellationTest.class);
    }
}
