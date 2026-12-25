package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageUIAccountingTest {
    public static void main(String[] args) throws Exception {
        Path repo = Paths.get(System.getProperty("s1.repo", System.getProperty("user.dir")));
        String src = new String(Files.readAllBytes(repo.resolve(
                "app/src/dev/idroid/panel/StorageActivity.java")), java.nio.charset.StandardCharsets.UTF_8);
        check("UI calls new scan API with cancellation and progress",
                src.contains("StorageManager.scan(app, cancel, listener"));
        check("UI no longer calls sampled scan", !src.contains("scan(this, 80)"));
        check("background thread used", src.contains("new Thread") && src.contains("\"storage-scan\""));
        check("cancellation on destroy", src.contains("scanGeneration++") && src.contains("onDestroy"));
        check("progress shown", src.contains("storage_scanning_progress"));
        check("cache reuse and invalidation", src.contains("StorageManager.CACHE")
                && src.contains("StorageManager.CACHE.invalidate()"));
        check("sample time displayed", src.contains("storage_sampled_at") && src.contains("formatTime"));
        check("physical top section uses physicalBytes", src.contains("storage_actual_physical")
                && src.contains("r.physicalBytes"));
        check("logical and sparse sections present", src.contains("storage_logical_size")
                && src.contains("storage_sparse_size") && src.contains("r.sparseBytes"));
        check("disk detail shows actual/logical/sparse", src.contains("storage_disk_detail")
                && src.contains("img.physicalBytes") && src.contains("img.sparseBytes"));
        check("duplicate buckets displayed", src.contains("storage_theoretical_reclaimable")
                && src.contains("storage_safe_reclaimable")
                && src.contains("storage_approval_reclaimable"));
        check("hard links and unverified groups displayed", src.contains("storage_hardlink_group")
                && src.contains("storage_unverified_group"));
        check("LogCenter entry retained via startActivityForResult", src.contains("LogCenterActivity.class")
                && src.contains("startActivityForResult"));
        check("read-only page: no delete API calls", !src.contains(".delete(") && !src.contains("rm -r"));
        int iActual = src.indexOf("storage_actual_title");
        int iLogical = src.indexOf("storage_logical_title");
        int iGuest = src.indexOf("storage_guest_title");
        int iOther = src.indexOf("storage_other_title");
        int iDup = src.indexOf("storage_dup_title");
        int iActions = src.indexOf("R.string.storage_actions");
        check("section order top -> logical -> guest -> other -> duplicate -> cleanup",
                iActual >= 0 && iActual < iLogical && iLogical < iGuest && iGuest < iOther
                        && iOther < iDup && iDup < iActions);

        Path res = repo.resolve("app/res");
        java.util.Map<String, String> en = strings(res.resolve("values/strings.xml"));
        java.util.Map<String, String> zh = strings(res.resolve("values-zh/strings.xml"));
        java.util.Map<String, String> hant = strings(res.resolve("values-b+zh+Hant/strings.xml"));
        for (String k : new String[]{"storage_actual_title", "storage_logical_title", "storage_guest_title",
                "storage_other_title", "storage_dup_title", "storage_sampled_at",
                "storage_theoretical_reclaimable", "storage_safe_reclaimable",
                "storage_approval_reclaimable", "storage_disk_detail"}) {
            check("resource present en/zh/hant: " + k, en.containsKey(k) && zh.containsKey(k) && hant.containsKey(k));
        }
        check("English note describes physical accounting",
                en.get("storage_note").contains("physical allocation"));
        check("Chinese note no longer says logical-only or sampled",
                !zh.get("storage_no_dup").contains("抽样") && zh.get("storage_note").contains("实际物理占用"));
        check("zh no_dup says complete SHA-256", zh.get("storage_no_dup").contains("完整 SHA-256"));

        try (Env e = new Env()) {
            e.file("cache/x.bin", 4096, 1);
            StorageManager.Report r = e.scan();
            String fp = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            StorageManager.CACHE.invalidate();
            check("cache empty after invalidate", StorageManager.CACHE.get(fp, System.currentTimeMillis()) == null);
            StorageManager.CACHE.put(fp, r);
            long now = System.currentTimeMillis();
            check("cached report reused for same fingerprint", StorageManager.CACHE.get(fp, now) == r);
            check("cached report expired by TTL",
                    StorageManager.CACHE.get(fp, now + StorageManager.CACHE_TTL_MS + 1L) == null);
            e.file("files/ios18/touched.txt", 1, 2);
            String fp2 = StorageManager.fingerprintFiles(e.root, e.files, e.home);
            check("file change invalidates fingerprint", !fp.equals(fp2));
            check("changed tree misses cache", StorageManager.CACHE.get(fp2, now) == null);
            StorageManager.CACHE.invalidate();
            check("bytes(UNKNOWN) literal", "UNKNOWN".equals(StorageManager.bytes(-1L)));
            check("bytes(GiB) uses GiB", StorageManager.bytes(128L * 1024 * 1024 * 1024).contains("GiB"));
            check("bytes(MiB) uses MiB", StorageManager.bytes(4L * 1024 * 1024).contains("MiB"));
        }
        finish(StorageUIAccountingTest.class);
    }

    private static java.util.Map<String, String> strings(Path p) throws Exception {
        String s = new String(Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8);
        java.util.Map<String, String> out = new java.util.HashMap<String, String>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<string name=\"([^\"]+)\">(.*?)</string>", java.util.regex.Pattern.DOTALL).matcher(s);
        while (m.find()) out.put(m.group(1), m.group(2));
        return out;
    }
}
