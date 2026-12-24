// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Offline evidence/doc fixture reader for the four Metal recovery audits (not runtime Metal). */
final class MetalAuditSupport {
    static File root() {
        File f = new File(System.getProperty("user.dir", ".")).getAbsoluteFile();
        while (f != null) {
            if (new File(f, "guest/camera/provider.m").isFile()) return f;
            f = f.getParentFile();
        }
        throw new AssertionError("worktree root not found from " + System.getProperty("user.dir"));
    }
    static String fixture() {
        try {
            return new String(Files.readAllBytes(new File(root(), "tests/android/metal-aegir-evidence.txt").toPath()),
                    StandardCharsets.UTF_8);
        } catch (Exception e) { throw new AssertionError(e); }
    }
    static String doc(String rel) {
        try {
            return new String(Files.readAllBytes(new File(root(), rel).toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) { throw new AssertionError(e); }
    }
    static void require(String hay, String needle, String what) {
        if (!hay.contains(needle)) throw new AssertionError("missing " + what + ": " + needle);
    }
}
