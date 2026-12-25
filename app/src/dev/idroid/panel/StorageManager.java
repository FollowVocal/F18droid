// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * R117.8 read-only storage accounting: physical block usage where stat is available, logical
 * length, duplicate copies by SHA-256, and protected categories. Never deletes anything.
 */
final class StorageManager {
    private StorageManager() {}

    static final class Item {
        final File file;
        final String path;
        final long size;
        final long physical;
        final boolean protectedData;
        Item(File f, String p, long s, long ph, boolean prot) {
            file = f; path = p; size = s; physical = ph; protectedData = prot;
        }
    }

    static final class DuplicateGroup {
        final String sha;
        final long size;
        final List<Item> copies;
        DuplicateGroup(String sha, long size, List<Item> copies) { this.sha = sha; this.size = size; this.copies = copies; }
        long reclaimable() { return size * Math.max(0, copies.size() - 1); }
    }

    static final class Report {
        final long appDataBytes, physicalBytes, fileCount;
        final List<Item> roots;           // files/ top level and files/ios18 one level
        final List<Item> largest;         // top 100
        final List<DuplicateGroup> duplicates;
        final List<String> protectedPaths;
        final String sampleLimit;
        Report(long app, long phys, long count, List<Item> roots, List<Item> largest,
               List<DuplicateGroup> dup, List<String> prot, String limit) {
            appDataBytes = app; physicalBytes = phys; fileCount = count; this.roots = roots;
            this.largest = largest; this.duplicates = dup; protectedPaths = prot; sampleLimit = limit;
        }
    }

    static long physicalSize(File f) {
        // Android's java.io.File has no block count; use FileStore/stat where possible via /proc? Keep logical plus sparse hint.
        return f.length();
    }

    static Report scan(Context c, int maxDupFiles) {
        File files = c.getFilesDir();
        File home = Kernel.home(c);
        List<Item> roots = new ArrayList<Item>();
        long total = 0;
        if (files != null && files.isDirectory()) {
            File[] top = files.listFiles();
            if (top != null) for (File f : top) {
                long s = isSymlink(f) ? 0 : size(f);
                roots.add(new Item(f, "files/" + f.getName(), s, physicalSize(f), false));
                total += s;
            }
        }
        if (home != null && home.isDirectory()) {
            File[] top = home.listFiles();
            if (top != null) for (File f : top) {
                long s = isSymlink(f) ? 0 : size(f);
                roots.add(new Item(f, "files/ios18/" + f.getName(), s, physicalSize(f), false));
            }
        }
        List<Item> all = new ArrayList<Item>();
        long[] count = new long[1];
        if (home != null) walk(home, home, all, count, 0);
        long logic = 0;
        for (Item it : all) logic += it.size;
        Collections.sort(all, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) { return Long.compare(b.size, a.size); }
        });
        List<Item> largest = new ArrayList<Item>(all.subList(0, Math.min(100, all.size())));

        // Duplicate candidates: same size (>=1MB), group sample only to keep background scan bounded.
        Map<Long, List<Item>> bySize = new HashMap<Long, List<Item>>();
        for (Item it : all) if (it.size >= 1024 * 1024) {
            List<Item> l = bySize.get(it.size);
            if (l == null) { l = new ArrayList<Item>(); bySize.put(it.size, l); }
            l.add(it);
        }
        List<Item> candidates = new ArrayList<Item>();
        for (Map.Entry<Long, List<Item>> e : bySize.entrySet()) {
            if (e.getValue().size() > 1) {
                // Compare root and experimental-test-root copies first; cap total hashes.
                for (Item it : e.getValue()) {
                    candidates.add(it);
                    if (candidates.size() >= maxDupFiles) break;
                }
            }
            if (candidates.size() >= maxDupFiles) break;
        }
        Map<String, List<Item>> byHash = new LinkedHashMap<String, List<Item>>();
        for (Item it : candidates) {
            try {
                String h = sha256(it.file);
                if (h == null) continue;
                String key = h + ":" + it.size;
                List<Item> l = byHash.get(key);
                if (l == null) { l = new ArrayList<Item>(); byHash.put(key, l); }
                l.add(it);
            } catch (IOException ignored) {}
        }
        List<DuplicateGroup> dups = new ArrayList<DuplicateGroup>();
        for (Map.Entry<String, List<Item>> e : byHash.entrySet()) {
            if (e.getValue().size() > 1) {
                String[] k = e.getKey().split(":");
                dups.add(new DuplicateGroup(k[0], Long.parseLong(k[1]), e.getValue()));
            }
        }
        Collections.sort(dups, new Comparator<DuplicateGroup>() {
            @Override public int compare(DuplicateGroup a, DuplicateGroup b) { return Long.compare(b.reclaimable(), a.reclaimable()); }
        });
        List<String> protectedPaths = new ArrayList<String>();
        protectedPaths.add("files/ios18/root (Guest root and user media)");
        protectedPaths.add("files/ios18/experimental-test-root (isolated experimental root)");
        protectedPaths.add("files/ios18/root/private/var/mobile/Media/DCIM (photos and videos)");
        protectedPaths.add("APK files, signing keystores, reports and Git bundles outside app data");
        String limit = "duplicate hashing capped at " + maxDupFiles + " files >= 1 MB; logical sizes, not Android Settings physical usage";
        return new Report(total, logic, count[0], roots, largest, dups, protectedPaths, limit);
    }

    private static void walk(File dir, File home, List<Item> out, long[] count, int depth) {
        if (depth > 12 || out.size() > 200000) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (count[0]++ > 500000) return;
            if (isSymlink(f)) continue;
            if (f.isDirectory()) {
                String n = f.getName();
                if (depth == 2 && (n.equals(".git") || n.equals("node_modules"))) continue;
                walk(f, home, out, count, depth + 1);
            } else if (f.isFile()) {
                out.add(new Item(f, rel(home, f), f.length(), physicalSize(f), isProtected(f)));
            }
        }
    }

    static boolean isProtectedPath(String p) {
        if (p == null) return true;
        return p.contains("/root/private/var/mobile/Media/") || p.contains("/root/private/var/containers/")
                || p.contains("/experimental-test-root/") || p.endsWith(".apk") || p.endsWith(".jks")
                || p.contains("/DCIM/") || p.contains("/PhotoData/");
    }

    private static boolean isProtected(File f) { return isProtectedPath(f.getPath()); }

    private static String rel(File home, File f) {
        try {
            String h = home.getCanonicalPath(), p = f.getCanonicalPath();
            return (p.startsWith(h + File.separator) ? p.substring(h.length() + 1) : f.getName());
        } catch (IOException e) { return f.getName(); }
    }

    private static long size(File f) {
        if (f.isFile()) return f.length();
        if (f.isDirectory()) {
            long n = 0;
            File[] fs = f.listFiles();
            if (fs != null) for (File x : fs) if (!isSymlink(x)) n += size(x);
            return n;
        }
        return 0;
    }

    private static boolean isSymlink(File f) {
        return Files.isSymbolicLink(f.toPath());
    }

    static String sha256(File f) throws IOException {
        if (!Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return null;
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); } catch (Exception e) { return null; }
        byte[] buf = new byte[1 << 20];
        try (FileInputStream in = new FileInputStream(f)) {
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte b : md.digest()) s.append(String.format(Locale.ROOT, "%02x", b));
        return s.toString();
    }

    static String bytes(long b) {
        if (b >= 1L << 30) return String.format(Locale.ROOT, "%.2f GB", b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.ROOT, "%.1f MB", b / (double) (1L << 20));
        if (b >= 1L << 10) return String.format(Locale.ROOT, "%.1f KB", b / (double) (1L << 10));
        return b + " B";
    }
}
