package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageProtectedRootTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            String dir = "files/ios18/root/System/Library/";
            File a = e.file(dir + "a.bin", 512 * 1024, 61);
            File b = new File(new File(e.root, dir), "b.bin");
            Files.copy(a.toPath(), b.toPath());
            StorageManager.Report r = e.scan();
            check("Guest root duplicate group found", r.duplicates.size() == 1);
            StorageManager.DuplicateGroup g = r.duplicates.isEmpty() ? null : r.duplicates.get(0);
            check("both Guest root copies protected", g != null && g.protectedCopies == 2);
            check("Guest root never safe reclaimable", r.safeReclaimable == 0L);
            check("Guest root never owner-approval reclaimable", r.ownerApprovalReclaimable == 0L);
            check("theoretical duplicate still visible", r.theoreticalReclaimable > 0L);
            check("protected bytes reported", r.protectedDuplicateBytes > 0L);
            check("isProtectedPath covers Guest root", StorageManager.isProtectedPath(a.getAbsolutePath()));
            check("isProtectedPath covers root itself", StorageManager.isProtectedPath("/data/user/0/p/files/ios18/root"));
            check("protected list marks Guest root permanent",
                    join(r.protectedPaths).contains("正式 Guest root"));
            check("protected list notes experimental root deleted, not reclaimable",
                    join(r.protectedPaths).contains("已删除")
                            && !join(r.protectedPaths).contains("isolated experimental root"));
            check("scan did not list experimental root", !join(r.protectedPaths).contains("experimental-test-root ("));
        }
        finish(StorageProtectedRootTest.class);
    }
    private static String join(java.util.List<String> xs) {
        StringBuilder sb = new StringBuilder();
        for (String x : xs) sb.append(x).append('\n');
        return sb.toString();
    }
}
