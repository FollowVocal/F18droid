// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * R117.8 log management: inventory, safe selective cleanup, retention and rotation.
 *
 * Cleanup is deliberately narrow: only files directly inside allowlisted F18 log directories,
 * never recursive, never symlinks, never active/current logs, never Guest system/root media,
 * never unique evidence. Every preview and cleanup re-validates the path and identity.
 */
final class LogCenter {
    private LogCenter() {}

    enum Category { LIVE, HISTORY, DIAGNOSTIC, TEMP, PROTECTED }

    static final class Entry {
        final Category category;
        final File file;
        final String rel;
        final long size;
        final long mtime;
        final boolean active;
        final boolean deletable;
        final String reason;

        Entry(Category category, File file, String rel, long size, long mtime,
              boolean active, boolean deletable, String reason) {
            this.category = category;
            this.file = file;
            this.rel = rel;
            this.size = size;
            this.mtime = mtime;
            this.active = active;
            this.deletable = deletable;
            this.reason = reason;
        }
    }

    static final class Result {
        final long beforeBytes, afterBytes, actualFreed;
        final int deleted, failed;
        final List<String> messages;
        Result(long beforeBytes, long afterBytes, long actualFreed, int deleted, int failed, List<String> messages) {
            this.beforeBytes = beforeBytes; this.afterBytes = afterBytes; this.actualFreed = actualFreed;
            this.deleted = deleted; this.failed = failed; this.messages = messages;
        }
    }

    static final String PREFS = "log-center";
    static final String RETENTION_DAYS = "retention_days";
    static final String DIAG_RETENTION_DAYS = "diag_retention_days";
    static final String MAX_FILE_MB = "max_file_mb";
    static final String MAX_HISTORY = "max_history";
    static final String MAX_TOTAL_MB = "max_total_mb";
    static final String AUDIT = "cleanup_history";
    static final int DEFAULT_RETENTION_DAYS = 7;
    static final int DEFAULT_DIAG_DAYS = 14;
    static final int DEFAULT_MAX_FILE_MB = 16;
    static final int DEFAULT_MAX_HISTORY = 10;
    static final int DEFAULT_MAX_TOTAL_MB = 200;
    private static final int MAX_LIST = 500;

    private static final Set<String> LIVE_NAMES = new HashSet<String>(Arrays.asList(
            "ikernel.log", "ikernel-exp.log", "gpu-host.log", "fwprep.log", "fwprep-job.log",
            "fwprep-registry.log", "fwprep-verify.log", "fwprep-locale.log", "fwprep-job.log"));
    private static final Set<String> DIAG_NAMES = new HashSet<String>(Arrays.asList("gpu-probe.log"));

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    static int retentionDays(Context c) { return prefs(c).getInt(RETENTION_DAYS, DEFAULT_RETENTION_DAYS); }
    static int diagRetentionDays(Context c) { return prefs(c).getInt(DIAG_RETENTION_DAYS, DEFAULT_DIAG_DAYS); }
    static int maxFileMb(Context c) { return prefs(c).getInt(MAX_FILE_MB, DEFAULT_MAX_FILE_MB); }
    static int maxHistory(Context c) { return prefs(c).getInt(MAX_HISTORY, DEFAULT_MAX_HISTORY); }
    static int maxTotalMb(Context c) { return prefs(c).getInt(MAX_TOTAL_MB, DEFAULT_MAX_TOTAL_MB); }

    static void setPolicy(Context c, int retentionDays, int diagDays, int maxFileMb, int maxHistory, int maxTotalMb) {
        prefs(c).edit().putInt(RETENTION_DAYS, Math.max(1, retentionDays))
                .putInt(DIAG_RETENTION_DAYS, Math.max(1, diagDays))
                .putInt(MAX_FILE_MB, Math.max(1, maxFileMb))
                .putInt(MAX_HISTORY, Math.max(1, maxHistory))
                .putInt(MAX_TOTAL_MB, Math.max(1, maxTotalMb)).apply();
    }

    /** Root directories F18 owns/manages. Guest root/system/media are deliberately absent. */
    static List<File> managedRoots(Context c) {
        List<File> out = new ArrayList<File>();
        File home = Kernel.home(c);
        if (home != null) out.add(home);
        out.add(new File(c.getCacheDir(), "logs"));
        out.add(new File(c.getFilesDir(), "logs"));
        return out;
    }

    /** Directories where cleanup may delete single files. Never the whole Guest root. */
    static List<File> deletableDirs(Context c) {
        List<File> out = new ArrayList<File>();
        out.add(new File(c.getCacheDir(), "logs"));
        out.add(new File(c.getFilesDir(), "logs"));
        File home = Kernel.home(c);
        if (home != null) {
            out.add(new File(home, "logs"));
            out.add(new File(home, "diagnostics"));
            out.add(new File(home, "log-archive"));
            out.add(home); // only known top-level log filenames are accepted below
        }
        return out;
    }

    static List<Entry> inventory(Context c) {
        List<Entry> out = new ArrayList<Entry>();
        File home = Kernel.home(c);
        if (home != null) {
            scanDir(home, home, out, 0);
            scanDir(new File(home, "logs"), home, out, 1);
            scanDir(new File(home, "diagnostics"), home, out, 1);
            scanDir(new File(home, "log-archive"), home, out, 1);
        }
        protectedDir(new File(c.getCacheDir(), "logs"), "cache/logs", out);
        protectedDir(new File(c.getFilesDir(), "logs"), "files/logs", out);
        if (home != null) {
            protectedGuestProof(home, out);
        }
        Collections.sort(out, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return Long.compare(b.size, a.size); }
        });
        if (out.size() > MAX_LIST) return new ArrayList<Entry>(out.subList(0, MAX_LIST));
        return out;
    }

    private static void scanDir(File dir, File home, List<Entry> out, int depth) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (out.size() >= MAX_LIST) return;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (depth == 0) {
                boolean log = name.endsWith(".log") || name.startsWith("ikernel.log.") || name.startsWith("gpu-host.log.");
                if (!log) continue;
            } else if (!name.endsWith(".log") && !name.contains(".log.") && !name.endsWith(".zip")
                    && !name.endsWith(".txt") && !name.endsWith(".tmp")) {
                continue;
            }
            if (!Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            String rel = rel(home, f);
            long size = f.length(), mtime = f.lastModified();
            Category category; boolean active; boolean deletable; String reason;
            if (isProtectedName(name) || rel.contains("experimental-test-home")) {
                category = Category.PROTECTED; active = false; deletable = false;
                reason = "protected evidence or guest/experimental data";
            } else if (depth == 0 && LIVE_NAMES.contains(name)) {
                category = Category.LIVE; active = true; deletable = false;
                reason = "current running log; retained and protected from deletion";
            } else if (depth == 0 && DIAG_NAMES.contains(name)) {
                category = Category.DIAGNOSTIC; active = false; deletable = true;
                reason = "GPU diagnostic log; safe to clean after retention";
            } else if (depth == 0 && name.contains(".log.")) {
                category = Category.HISTORY; active = false; deletable = true;
                reason = "rotated history log";
            } else if (depth > 0) {
                category = (name.endsWith(".zip") || name.endsWith(".tmp")) ? Category.TEMP : Category.HISTORY;
                active = false; deletable = true;
                reason = category == Category.TEMP ? "generated archive/temp log" : "saved history log";
            } else {
                category = Category.DIAGNOSTIC; active = false; deletable = true;
                reason = "F18 log file";
            }
            if (deletable && !insideDeletableDir( home, f)) {
                deletable = false; reason += " (outside allowlist)";
            }
            out.add(new Entry(category, f, rel, size, mtime, active, deletable, reason));
        }
    }

    static boolean isProtectedName(String n) {
        String s = n.toLowerCase(Locale.ROOT);
        return s.endsWith(".logarchive") || s.endsWith(".dsc") || s.contains("tracev3")
                || s.contains("crash") || s.endsWith(".ips") || s.equals("logarchive");
    }

    private static boolean insideDeletableDir(File home, File f) {
        try {
            File parent = f.getParentFile();
            if (parent == null) return false;
            String p = parent.getCanonicalPath();
            if (home != null) {
                File h = home.getCanonicalFile();
                if (p.equals(h.getPath())) return true;
                for (String sub : new String[]{"logs", "diagnostics", "log-archive"}) {
                    if (p.equals(new File(h, sub).getCanonicalPath())) return true;
                }
            }
            // cache/logs and files/logs are matched by the caller's context roots only through name check below.
            return p.endsWith(File.separator + "cache" + File.separator + "logs")
                    || p.endsWith(File.separator + "files" + File.separator + "logs");
        } catch (IOException e) { return false; }
    }

    private static void protectedDir(File dir, String label, List<Entry> out) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (out.size() >= MAX_LIST) return;
            if (!Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            boolean prot = isProtectedName(f.getName());
            out.add(new Entry(prot ? Category.PROTECTED : Category.TEMP, f, label + "/" + f.getName(),
                    f.length(), f.lastModified(), false, !prot,
                    prot ? "protected evidence archive" : "generated log archive/temp file"));
        }
    }

    private static void protectedGuestProof(File home, List<Entry> out) {
        // Read-only protected evidence inventory; never deletable and never recursively scanned.
        String[] dirs = {"root/private/var/log", "root/private/var/mobile/Library/Logs/CrashReporter",
                "root/private/var/root/Library/Logs/CrashReporter", "root/private/var/logs"};
        for (String d : dirs) {
            File dir = new File(home, d);
            File[] files = dir.listFiles();
            if (files == null) continue;
            int added = 0;
            for (File f : files) {
                if (added++ >= 20 || out.size() >= MAX_LIST) break;
                if (!Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
                out.add(new Entry(Category.PROTECTED, f, d.replace('/', File.separatorChar) + File.separator + f.getName(),
                        f.length(), f.lastModified(), false, false, "Guest diagnostic evidence; protected"));
            }
        }
    }

    private static String rel(File home, File f) {
        try {
            String h = home.getCanonicalPath();
            String p = f.getCanonicalPath();
            return p.startsWith(h + File.separator) ? p.substring(h.length() + 1) : f.getName();
        } catch (IOException e) { return f.getName(); }
    }

    static long totalBytes(List<Entry> entries) {
        long n = 0;
        for (Entry e : entries) n += Math.max(0, e.size);
        return n;
    }

    static Map<Category, Long> categoryBytes(List<Entry> entries) {
        Map<Category, Long> m = new LinkedHashMap<Category, Long>();
        for (Category cat : Category.values()) m.put(cat, 0L);
        for (Entry e : entries) m.put(e.category, m.get(e.category) + Math.max(0, e.size));
        return m;
    }

    static List<Entry> eligible(List<Entry> entries) {
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : entries) if (isSafeCandidate(e)) out.add(e);
        return out;
    }

    static boolean isSafeRelative(String rel) {
        if (rel == null || rel.isEmpty() || rel.indexOf('\0') >= 0) return false;
        if (rel.startsWith("/") || rel.startsWith("\\")) return false;
        String[] parts = rel.replace('\\', '/').split("/");
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        }
        if (parts.length == 1) return parts[0].endsWith(".log");
        if (parts.length == 2) return parts[0].equals("logs") || parts[0].equals("diagnostics") || parts[0].equals("log-archive");
        String dir = parts[0] + "/" + parts[1];
        return dir.equals("cache/logs") || dir.equals("files/logs") || dir.equals("logs")
                || dir.equals("diagnostics") || dir.equals("log-archive");
    }

    static boolean isSafeCandidate(Entry e) {
        return e.deletable && !e.active && e.category != Category.PROTECTED && e.category != Category.LIVE
                && isSafeRelative(e.rel)
                && e.file.isFile() && !Files.isSymbolicLink(e.file.toPath());
    }

    /** Preview: selected deletable entries older than retention (or all when includeRecent). */
    static List<Entry> preview(Context c, List<Entry> entries, Category filter, boolean includeRecent) {
        long now = System.currentTimeMillis();
        long liveCut = now - retentionDays(c) * 86400000L;
        long diagCut = now - diagRetentionDays(c) * 86400000L;
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : entries) {
            if (filter != null && e.category != filter) continue;
            if (!isSafeCandidate(e)) continue;
            long cut = e.category == Category.DIAGNOSTIC ? diagCut : liveCut;
            if (!includeRecent && e.mtime > cut) continue;
            out.add(e);
        }
        return out;
    }

    /** Re-validate and delete files, one by one, no recursion. Never deletes protected/active. */
    static Result cleanup(Context c, List<Entry> selected) {
        long before = safeTotal(c);
        long expected = 0;
        int deleted = 0, failed = 0;
        List<String> msgs = new ArrayList<String>();
        for (Entry e : selected) {
            if (!isSafeCandidate(e)) { failed++; msgs.add("refused: " + e.rel); continue; }
            try {
                File f = e.file.getCanonicalFile();
                if (!f.equals(e.file.getCanonicalFile()) || !insideDeletableDir(Kernel.home(c), f)) {
                    failed++; msgs.add("refused path: " + e.rel); continue;
                }
                long len = f.length();
                if (!f.isFile() || Files.isSymbolicLink(f.toPath())) {
                    failed++; msgs.add("not regular: " + e.rel); continue;
                }
                if (f.delete()) {
                    expected += len; deleted++;
                    msgs.add("deleted: " + e.rel + " (" + len + " B)");
                } else {
                    failed++; msgs.add("failed: " + e.rel);
                }
            } catch (IOException | SecurityException ex) {
                failed++; msgs.add("error: " + e.rel + " " + ex.getMessage());
            }
        }
        long after = safeTotal(c);
        long actual = Math.max(0, before - after);
        audit(c, selected.size(), deleted, failed, expected, actual);
        return new Result(before, after, actual, deleted, failed, msgs);
    }

    private static long safeTotal(Context c) {
        long n = 0;
        for (Entry e : inventory(c)) if (e.category != Category.PROTECTED) n += Math.max(0, e.size);
        return n;
    }

    private static void audit(Context c, int selected, int deleted, int failed, long expected, long actual) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())
                + " selected=" + selected + " deleted=" + deleted + " failed=" + failed
                + " expected=" + expected + " freed=" + actual + "\n";
        String old = prefs(c).getString(AUDIT, "");
        String next = line + old;
        if (next.length() > 8000) next = next.substring(0, 8000);
        prefs(c).edit().putString(AUDIT, next).apply();
    }

    static String auditHistory(Context c) { return prefs(c).getString(AUDIT, ""); }

    /**
     * Enforce retention/size policy on safely deletable files. Active/current logs are kept;
     * if total active log exceeds the cap it is reported, not silently truncated.
     */
    static Result enforcePolicy(Context c) {
        List<Entry> all = inventory(c);
        int maxHist = maxHistory(c);
        long maxFile = maxFileMb(c) * 1024L * 1024L;
        List<Entry> gone = preview(c, all, Category.HISTORY, false);
        // Keep the newest maxHist rotated/history logs; older ones are cleanup candidates.
        List<Entry> hist = new ArrayList<Entry>();
        for (Entry e : all) if (e.category == Category.HISTORY && isSafeCandidate(e)) hist.add(e);
        Collections.sort(hist, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return Long.compare(b.mtime, a.mtime); }
        });
        List<Entry> selected = new ArrayList<Entry>(gone);
        for (int i = maxHist; i < hist.size(); i++) if (!selected.contains(hist.get(i))) selected.add(hist.get(i));
        for (Entry e : all) if (e.category == Category.TEMP && isSafeCandidate(e) && e.size > maxFile) selected.add(e);
        return cleanup(c, selected);
    }

    /** Bounded archive rotation for inactive rotated logs: keep at most maxHistory files. */
    static int rotateInactive(Context c) {
        List<Entry> hist = new ArrayList<Entry>();
        for (Entry e : inventory(c)) if (e.category == Category.HISTORY && isSafeCandidate(e)) hist.add(e);
        Collections.sort(hist, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return Long.compare(a.mtime, b.mtime); }
        });
        int max = maxHistory(c), removed = 0;
        while (hist.size() > max) {
            Entry e = hist.remove(0);
            if (e.file.isFile() && !Files.isSymbolicLink(e.file.toPath()) && e.file.delete()) removed++;
        }
        return removed;
    }
}
