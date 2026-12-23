// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;

/**
 * R117.1.4C runtime hashing and Linux/Android /proc process identity helpers.
 * The same code is host-testable with a synthetic proc root.
 */
final class HostRuntimeHash {
    private HostRuntimeHash() { }

    static final class ProcessIdentity {
        long pid;
        long uid;
        long startTimeTicks;
        String realPath = "";
        String sha256 = "";

        boolean isValid() {
            return pid > 0 && uid >= 0 && startTimeTicks > 0
                    && realPath != null && !realPath.isEmpty()
                    && sha256 != null && sha256.length() == 64;
        }
    }

    static byte[] sha256Bytes(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    static String sha256Hex(byte[] data) { return hex(sha256Bytes(data)); }

    static String sha256(File file) throws IOException {
        if (file == null || !file.isFile()) throw new IOException("not a file: " + file);
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        byte[] buf = new byte[1 << 16];
        long total = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                total += n;
                if (total > (512L << 20)) throw new IOException("file exceeds hash limit");
            }
        }
        return hex(md.digest());
    }

    static String sha256(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Field 22 (starttime in clock ticks) from /proc/&lt;pid&gt;/stat. */
    static long parseStartTime(String stat) throws IOException {
        if (stat == null) throw new IOException("stat null");
        int close = stat.lastIndexOf(')');
        if (close < 0 || close + 2 >= stat.length()) throw new IOException("stat malformed");
        String[] f = stat.substring(close + 2).trim().split("\\s+");
        if (f.length <= 19) throw new IOException("stat too short");
        try {
            return Long.parseLong(f[19]);
        } catch (NumberFormatException e) {
            throw new IOException("stat starttime malformed");
        }
    }

    /** Real UID from /proc/&lt;pid&gt;/status Uid: line (first number). */
    static long parseUid(String status) throws IOException {
        if (status == null) throw new IOException("status null");
        for (String line : status.split("\n")) {
            if (!line.startsWith("Uid:")) continue;
            String[] f = line.substring(4).trim().split("\\s+");
            if (f.length < 1) break;
            try {
                return Long.parseLong(f[0]);
            } catch (NumberFormatException e) {
                throw new IOException("status uid malformed");
            }
        }
        throw new IOException("status uid missing");
    }

    static String readText(File f, int limit) throws IOException {
        if (!f.isFile()) throw new IOException("missing " + f);
        if (f.length() > limit) throw new IOException("too large " + f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (FileInputStream in = new FileInputStream(f)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n > limit) throw new IOException("too large " + f);
                out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static ProcessIdentity capture(long pid, File procRoot) throws IOException {
        if (pid <= 0) throw new IOException("invalid pid");
        File p = new File(procRoot, Long.toString(pid));
        Path exeLink = new File(p, "exe").toPath();
        String target;
        try {
            target = Files.readSymbolicLink(exeLink).toString();
        } catch (Exception e) {
            throw new IOException("exe unreadable: " + e.getMessage());
        }
        if (target.endsWith(" (deleted)")) target = target.substring(0, target.length() - 10);
        Path real;
        try {
            real = Paths.get(target).toRealPath();
        } catch (Exception e) {
            throw new IOException("exe realpath failed: " + e.getMessage());
        }
        ProcessIdentity id = new ProcessIdentity();
        id.pid = pid;
        id.realPath = real.toString();
        id.sha256 = sha256(real.toFile());
        id.startTimeTicks = parseStartTime(readText(new File(p, "stat"), 8192));
        id.uid = parseUid(readText(new File(p, "status"), 16384));
        if (!id.isValid()) throw new IOException("identity incomplete");
        return id;
    }

    static boolean matches(ProcessIdentity expected, ProcessIdentity current) {
        return expected != null && current != null && expected.isValid() && current.isValid()
                && expected.pid == current.pid
                && expected.uid == current.uid
                && expected.startTimeTicks == current.startTimeTicks
                && expected.realPath.equals(current.realPath)
                && expected.sha256.equals(current.sha256);
    }

    static boolean verify(ProcessIdentity expected, File procRoot) {
        try {
            return matches(expected, capture(expected.pid, procRoot));
        } catch (Exception e) {
            return false;
        }
    }

    /** Atomic text write with file fsync and rename (device record persistence). */
    static void writeAtomic(File target, String text) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("cannot create directory");
        File tmp = new File(target.getPath() + ".tmp");
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(b);
            out.getFD().sync();
        }
        try {
            Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        try (java.nio.channels.FileChannel d = java.nio.channels.FileChannel.open(
                parent.toPath(), java.nio.file.StandardOpenOption.READ)) {
            d.force(true);
        } catch (Exception ignored) {
            // Directory fsync is not supported by every host filesystem; the file
            // itself and atomic rename are already durable.
        }
    }

    static void writeProcessRecord(File target, ProcessIdentity id) throws IOException {
        if (!id.isValid()) throw new IOException("invalid process identity");
        writeAtomic(target, "pid=" + id.pid + "\nuid=" + id.uid
                + "\nstarttime=" + id.startTimeTicks + "\nexe=" + id.realPath
                + "\nsha256=" + id.sha256 + "\n");
    }

    static ProcessIdentity readProcessRecord(File target) {
        if (target == null || !target.isFile() || target.length() > 4096) return null;
        try {
            ProcessIdentity id = new ProcessIdentity();
            for (String line : readText(target, 4096).split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq), v = line.substring(eq + 1).trim();
                if (k.equals("pid")) id.pid = Long.parseLong(v);
                else if (k.equals("uid")) id.uid = Long.parseLong(v);
                else if (k.equals("starttime")) id.startTimeTicks = Long.parseLong(v);
                else if (k.equals("exe")) id.realPath = v;
                else if (k.equals("sha256")) id.sha256 = v;
            }
            return id.isValid() ? id : null;
        } catch (Exception e) {
            return null;
        }
    }
}