package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

public final class LogCenterHostTest {
    static int pass, fail;
    static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }
    static LogCenter.Entry entry(LogCenter.Category cat, File f, String rel, boolean active, boolean del) {
        return new LogCenter.Entry(cat, f, rel, f.length(), f.lastModified(), active, del, "test");
    }
    public static void main(String[] args) throws Exception {
        check("traversal rejected", !LogCenter.isSafeRelative("../root/private/var/log/x"));
        check("absolute rejected", !LogCenter.isSafeRelative("/data/user/0/x/files/ikernel.log"));
        check("nested traversal rejected", !LogCenter.isSafeRelative("logs/../../root/x"));
        check("empty rejected", !LogCenter.isSafeRelative(""));
        check("nul rejected", !LogCenter.isSafeRelative("logs/a\0b"));
        check("top log allowed", LogCenter.isSafeRelative("gpu-probe.log"));
        check("top non-log rejected", !LogCenter.isSafeRelative("root"));
        check("logs dir allowed", LogCenter.isSafeRelative("logs/old.log"));
        check("cache logs allowed", LogCenter.isSafeRelative("cache/logs/F18droid-logs.zip"));
        check("files logs allowed", LogCenter.isSafeRelative("files/logs/old.log"));
        check("guest var log rejected", !LogCenter.isSafeRelative("root/private/var/log/system.log"));
        check("logarchive protected", LogCenter.isProtectedName("capture.logarchive"));
        check("tracev3 protected", LogCenter.isProtectedName("x.tracev3"));
        check("dsc protected", LogCenter.isProtectedName("dyld.dsc"));
        check("crash protected", LogCenter.isProtectedName("crash.log"));
        check("normal log not protected", !LogCenter.isProtectedName("gpu-probe.log"));
        check("DCIM protected", StorageManager.isProtectedPath("/x/root/private/var/mobile/Media/DCIM/a.MOV"));
        check("experimental root protected", StorageManager.isProtectedPath("/x/experimental-test-root/System/a"));
        check("apk protected", StorageManager.isProtectedPath("/x/F18droid.apk"));
        check("normal log not protected path", !StorageManager.isProtectedPath("/x/gpu-client.log"));

        File dir = Files.createTempDirectory("r1178-logtest").toFile();
        File f = new File(dir, "gpu-probe.log"); f.createNewFile();
        check("safe diagnostic allowed", LogCenter.isSafeCandidate(entry(LogCenter.Category.DIAGNOSTIC, f, "gpu-probe.log", false, true)));
        check("active log refused", !LogCenter.isSafeCandidate(entry(LogCenter.Category.LIVE, f, "gpu-host.log", true, false)));
        check("protected refused", !LogCenter.isSafeCandidate(entry(LogCenter.Category.PROTECTED, f, "gpu-probe.log", false, false)));
        check("protected category cannot be candidate", !LogCenter.isSafeCandidate(entry(LogCenter.Category.PROTECTED, f, "gpu-probe.log", false, true)));
        check("traversal entry refused", !LogCenter.isSafeCandidate(entry(LogCenter.Category.DIAGNOSTIC, f, "../gpu-probe.log", false, true)));
        File link = new File(dir, "link.log");
        Files.createSymbolicLink(link.toPath(), f.toPath());
        check("symlink refused", !LogCenter.isSafeCandidate(entry(LogCenter.Category.TEMP, link, "logs/link.log", false, true)));
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
