package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageProtectedReleaseAssetsTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            String[] paths = {
                    "files/release/F18droid.apk",
                    "files/release/preview-test.jks",
                    "files/release/evidence.bundle",
                    "files/ios18/reports/R117.8.md",
                    "files/ios18/evidence/diag.txt"
            };
            for (int i = 0; i < paths.length; i++) {
                File a = e.file(paths[i], 64 * 1024, 80 + i);
                String n = a.getName();
                String copyName = n.contains(".") ? n.substring(0, n.lastIndexOf('.')) + "-copy" + n.substring(n.lastIndexOf('.')) : n + "-copy";
                File b = new File(a.getParentFile(), copyName);
                Files.copy(a.toPath(), b.toPath());
                check("protected path rule: " + a.getName(),
                        StorageManager.isProtectedPath(a.getAbsolutePath()));
            }
            StorageManager.Report r = e.scan();
            check("all five protected pairs grouped", r.duplicates.size() == 5);
            check("all copies protected", r.protectedDuplicateCopies == 10);
            check("no safe reclaimable for release assets", r.safeReclaimable == 0L);
            check("no owner approval reclaimable for release assets", r.ownerApprovalReclaimable == 0L);
            check("theoretical still visible but not actionable", r.theoreticalReclaimable > 0L);
            check("plain GPU log path is not legacy-protected", !StorageManager.isProtectedPath("/x/gpu-client.log"));
            check("legacy DCIM path still protected",
                    StorageManager.isProtectedPath("/x/root/private/var/mobile/Media/DCIM/a.MOV"));
            check("legacy experimental root remains blocked for LogCenter safety",
                    StorageManager.isProtectedPath("/x/experimental-test-root/System/a"));
            check("no delete/clean method exposed", noDelete());
        }
        finish(StorageProtectedReleaseAssetsTest.class);
    }
    private static boolean noDelete() {
        for (java.lang.reflect.Method m : StorageManager.class.getDeclaredMethods()) {
            String n = m.getName().toLowerCase();
            if (n.contains("delete") || n.contains("clean")) return false;
        }
        return true;
    }
}
