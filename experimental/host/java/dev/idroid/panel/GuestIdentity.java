// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * R117.1.4C Guest identity parser for the real DEV-A four-field identity file.
 * The four fields omit machine, so iPhone14,7 is the default for an iPhone root;
 * that default is never sufficient by itself: SystemVersion.plist and the
 * DeviceTree (when present) must agree, otherwise the result is UnknownBuild and
 * the experimental path fails closed. Guest files are only read, never modified.
 */
final class GuestIdentity {
    static final String TARGET_MACHINE = "iPhone14,7";
    static final String TARGET_VERSION = "18.6.2";
    static final String TARGET_BUILD = "22G100";
    static final String TARGET_DARWIN = "24.6.0";
    static final String DEFAULT_BOARD = "D27AP";

    static final class Outcome {
        boolean valid;
        String machine = "";
        String version = "";
        String build = "";
        String darwin = "";
        String board = "";
        String reason = "identity_missing";
    }

    private GuestIdentity() { }

    private static String readLimited(File f, int limit) throws IOException {
        if (!f.isFile()) throw new IOException("missing");
        if (f.length() > limit) throw new IOException("too large");
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    private static String plistValue(String xml, String key) {
        String k = "<key>" + key + "</key>";
        int at = xml.indexOf(k);
        if (at < 0) return "";
        int s = xml.indexOf("<string>", at + k.length());
        int e = xml.indexOf("</string>", s);
        if (s < 0 || e < 0) return "";
        return xml.substring(s + "<string>".length(), e).trim();
    }

    static Outcome parse(File guestRoot) {
        Outcome out = new Outcome();
        if (guestRoot == null || !guestRoot.isDirectory()) {
            out.reason = "guest_root_missing";
            return out;
        }
        File identity = new File(guestRoot, "System/Library/Caches/idroid/identity");
        String text;
        try {
            text = readLimited(identity, 4096);
        } catch (IOException e) {
            out.reason = "identity_unreadable";
            return out;
        }
        String machine = "", version = "", build = "", release = "", kern = "", board = "";
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) { out.reason = "identity_malformed"; return out; }
            String k = line.substring(0, eq).trim();
            String v = line.substring(eq + 1).trim();
            if (v.isEmpty()) { out.reason = "identity_malformed"; return out; }
            if (k.equals("machine")) machine = v;
            else if (k.equals("os_version")) version = v;
            else if (k.equals("os_build")) build = v;
            else if (k.equals("os_release")) release = v;
            else if (k.equals("kern_version")) kern = v;
            else if (k.equals("board")) board = v;
            else { out.reason = "identity_unknown_field"; return out; }
        }
        if (version.isEmpty() || build.isEmpty() || release.isEmpty() || kern.isEmpty()) {
            out.reason = "identity_missing_field";
            return out;
        }
        if (machine.isEmpty()) machine = TARGET_MACHINE;
        if (!TARGET_MACHINE.equals(machine)) { out.reason = "machine_mismatch"; return out; }
        if (!TARGET_VERSION.equals(version)) { out.reason = "product_version_mismatch"; return out; }
        if (!TARGET_BUILD.equals(build)) { out.reason = "build_mismatch"; return out; }
        if (!TARGET_DARWIN.equals(release)) { out.reason = "darwin_mismatch"; return out; }
        if (!kern.startsWith("Darwin Kernel Version 24.6.0")) {
            out.reason = "kern_version_mismatch";
            return out;
        }
        if (!board.isEmpty() && !DEFAULT_BOARD.equals(board)) {
            out.reason = "board_mismatch";
            return out;
        }

        // Cross-check the root's SystemVersion.plist. A missing/inconsistent plist
        // is UnknownBuild; the four-field identity alone is not proof.
        File sv = new File(guestRoot, "System/Library/CoreServices/SystemVersion.plist");
        try {
            String xml = readLimited(sv, 16384);
            String pv = plistValue(xml, "ProductVersion");
            String pb = plistValue(xml, "ProductBuildVersion");
            if (!TARGET_VERSION.equals(pv) || !TARGET_BUILD.equals(pb)) {
                out.reason = "system_version_mismatch";
                return out;
            }
        } catch (IOException e) {
            out.reason = "system_version_unreadable";
            return out;
        }

        // DeviceTree/board is optional when unavailable, but if present it must
        // carry the D27AP/iPhone14,7 identity. A conflicting tree fails closed.
        File dt = new File(guestRoot, "System/Library/Caches/idroid/DeviceTree");
        if (dt.isFile()) {
            try {
                FileInputStream in = new FileInputStream(dt);
                byte[] buf = new byte[(int) Math.min(dt.length(), 1 << 20)];
                int off = 0, n;
                while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
                in.close();
                String raw = new String(buf, 0, off, StandardCharsets.ISO_8859_1);
                if (raw.contains(DEFAULT_BOARD) || raw.contains("D27AP".toLowerCase())
                        || raw.contains(TARGET_MACHINE)) {
                    board = DEFAULT_BOARD;
                } else {
                    out.reason = "device_tree_mismatch";
                    return out;
                }
            } catch (IOException e) {
                out.reason = "device_tree_unreadable";
                return out;
            }
        } else {
            board = "unavailable";
        }

        out.valid = true;
        out.machine = machine;
        out.version = version;
        out.build = build;
        out.darwin = release;
        out.board = board;
        out.reason = "verified";
        return out;
    }
}