package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** R116.10.8 offline GPU bundle integrity check (no device). */
public class GpuBundleIntegrityTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    public static void main(String[] args) throws Exception {
        Path repo = Paths.get(System.getProperty("r116108.repo", System.getProperty("user.dir"))).toAbsolutePath().normalize();
        Path bundle = Paths.get(System.getenv().getOrDefault("R116108_BUNDLE",
            repo.resolve("build/gpu/bundle/reims-graphics.bundle").toString())).toAbsolutePath().normalize();
        if (!Files.isDirectory(bundle)) {
            System.out.println("SKIP: GPU bundle not built at " + bundle);
            System.out.println("GpuBundleIntegrityTest: SKIPPED");
            return;
        }
        for (String f : new String[]{"reims-graphics", "Info.plist", "_CodeSignature/CodeResources"}) {
            check(Files.isRegularFile(bundle.resolve(f)), "bundle contains " + f);
        }
        Path wire = bundle.resolve("wire-version-3");
        check(Files.exists(wire) && Files.size(wire) == 0, "bundle contains empty wire-version-3");
        String plist = new String(Files.readAllBytes(bundle.resolve("Info.plist")), StandardCharsets.UTF_8);
        check(plist.contains("reims-graphics"), "Info.plist names reims-graphics");
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(bundle)) {
            for (Path p : ds) {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                check(!(name.endsWith(".apk") || name.endsWith(".aab") || name.endsWith(".jks") || name.endsWith(".keystore")),
                      "no APK/AAB/keystore in GPU bundle: " + p.getFileName());
            }
        }
        if (fails > 0) { System.out.println("GpuBundleIntegrityTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("GpuBundleIntegrityTest: PASS (bundle files present, no APK/keystore)");
    }
}
