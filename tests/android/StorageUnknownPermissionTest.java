package dev.idroid.panel;

import java.io.File;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageUnknownPermissionTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            File denied = e.dir("cache/denied");
            e.file("cache/denied/secret.bin", 4096, 101);
            chmod000(denied);
            try {
                StorageManager.Report r = e.scan();
                check("unreadable path marked UNKNOWN", r.unknownCount >= 1);
                check("scan complete=false when UNKNOWN exists", !r.complete && !r.cancelled);
                check("UNKNOWN path recorded", !r.unknownPaths.isEmpty()
                        && r.unknownPaths.get(0).contains("cache/denied"));
                check("UNKNOWN not silently treated as zero-byte success",
                        r.unknownCount > 0 && StorageManager.bytes(StorageManager.UNKNOWN).equals("UNKNOWN"));
                check("unknown scan still keeps known physical total", r.physicalBytes >= 0L);
            } finally {
                chmod700(denied);
            }
            StorageManager.Report again = e.scan();
            check("after permissions restored, scan is complete", again.complete && again.unknownCount == 0);
            check("secret file now counted", again.fileCount >= 1);
        }
        finish(StorageUnknownPermissionTest.class);
    }
}
