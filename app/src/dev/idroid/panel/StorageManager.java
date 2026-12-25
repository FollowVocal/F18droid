// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.os.StatFs;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * R117.8-S1 read-only storage accounting.
 *
 * <p>Physical usage is the filesystem allocation from {@code lstat(2) st_blocks * 512}. Logical
 * size is {@code st_size}. Sparse bytes are only the estimated logical minus physical difference
 * and are never treated as reclaimable space. Hard links are counted once by (dev, inode);
 * symlinks are recorded but never followed. Duplicate detection hashes the complete content of
 * every same-size regular, non-sparse candidate above the configured threshold: there is no
 * sample count cap. This class never deletes or modifies user files.
 */
final class StorageManager {
    private StorageManager() {}

    static final long UNKNOWN = -1L;
    static final long BLOCK_BYTES = 512L;
    static final int DEFAULT_MIN_DUP_BYTES = 1024 * 1024;
    static final int MAX_WALK_DEPTH = 96;
    static final int HASH_BUFFER_BYTES = 1 << 20;
    static final long CACHE_TTL_MS = 60_000L;
    static final int LARGEST_LIMIT = 100;

    enum FileType { REGULAR, DIRECTORY, SYMLINK, OTHER, UNKNOWN }

    enum Category {
        GUEST_ROOT_OTHER, GUEST_MEDIA, GUEST_LOG, GUEST_DISK,
        HOST_LOG, CACHE, CAMERA_RESOURCE, OTHER_RUNTIME
    }

    /** One lstat result. physicalBytes is st_blocks * 512; UNKNOWN means st_blocks unavailable. */
    static final class Stat {
        final FileType type;
        final long logicalBytes;
        final long physicalBytes;
        final long inode;
        final long device;
        final long linkCount;
        final long mtimeMillis;
        final boolean known;

        Stat(FileType type, long logical, long physical, long ino, long dev, long nlink,
             long mtime, boolean known) {
            this.type = type;
            this.logicalBytes = logical;
            this.physicalBytes = physical;
            this.inode = ino;
            this.device = dev;
            this.linkCount = nlink;
            this.mtimeMillis = mtime;
            this.known = known;
        }

        static Stat unknown() {
            return new Stat(FileType.UNKNOWN, UNKNOWN, UNKNOWN, 0, 0, 0, 0, false);
        }
    }

    interface StatProvider {
        Stat lstat(File file);
    }

    interface Cancellation {
        boolean isCancelled();
    }

    interface ProgressListener {
        void onProgress(Progress progress);
    }

    static final Cancellation NEVER = new Cancellation() {
        @Override public boolean isCancelled() { return false; }
    };

    static final class CancelledException extends IOException {
        CancelledException() { super("scan cancelled"); }
    }

    static final class Progress {
        final long visited, files, dirs, logicalBytes, physicalBytes;
        final String path;

        Progress(long visited, long files, long dirs, long logical, long physical, String path) {
            this.visited = visited;
            this.files = files;
            this.dirs = dirs;
            this.logicalBytes = logical;
            this.physicalBytes = physical;
            this.path = path;
        }
    }

    static final class Item {
        final File file;
        final String path;
        final String relPath;
        final long logicalBytes;
        final long physicalBytes;
        final long sparseBytes;
        final long linkCount;
        final long inode;
        final long device;
        final long mtimeMillis;
        final FileType type;
        final Category category;
        final boolean physicalKnown;
        final boolean protectedData;
        final boolean safeDuplicateWhitelist;

        Item(File file, String relPath, long logical, long physical, long sparse, long nlink,
             long ino, long dev, long mtime, FileType type, Category category, boolean known,
             boolean protectedData, boolean safeWhitelist) {
            this.file = file;
            this.path = relPath;
            this.relPath = relPath;
            this.logicalBytes = logical;
            this.physicalBytes = physical;
            this.sparseBytes = sparse;
            this.linkCount = nlink;
            this.inode = ino;
            this.device = dev;
            this.mtimeMillis = mtime;
            this.type = type;
            this.category = category;
            this.physicalKnown = known;
            this.protectedData = protectedData;
            this.safeDuplicateWhitelist = safeWhitelist;
        }
    }

    static final class DuplicateGroup {
        final String sha256;
        final long logicalSize;
        final List<Item> copies;
        final long theoreticalReclaimable;
        final long safeReclaimable;
        final long ownerApprovalReclaimable;
        final long protectedBytes;
        final int protectedCopies;

        DuplicateGroup(String sha256, long logicalSize, List<Item> copies,
                       long theoretical, long safe, long approval, long protectedBytes, int protectedCopies) {
            this.sha256 = sha256;
            this.logicalSize = logicalSize;
            this.copies = copies;
            this.theoreticalReclaimable = theoretical;
            this.safeReclaimable = safe;
            this.ownerApprovalReclaimable = approval;
            this.protectedBytes = protectedBytes;
            this.protectedCopies = protectedCopies;
        }

        long reclaimable() { return theoreticalReclaimable; }
    }

    static final class HardLinkGroup {
        final long inode;
        final long device;
        final long linkCount;
        final long physicalBytes;
        final long logicalBytes;
        final List<Item> links;

        HardLinkGroup(long inode, long device, long linkCount, long physical, long logical, List<Item> links) {
            this.inode = inode;
            this.device = device;
            this.linkCount = linkCount;
            this.physicalBytes = physical;
            this.logicalBytes = logical;
            this.links = links;
        }

        long dedupedBytes() {
            return physicalBytes * Math.max(0, links.size() - 1);
        }
    }

    /** Same-size candidate group for which complete SHA-256 was not obtained. Never a duplicate. */
    static final class SimilarGroup {
        final long size;
        final List<Item> files;
        final String reason;

        SimilarGroup(long size, List<Item> files, String reason) {
            this.size = size;
            this.files = files;
            this.reason = reason;
        }
    }

    static final class Availability {
        final long totalBytes;
        final long availableBytes;
        final boolean known;

        Availability(long total, long available, boolean known) {
            this.totalBytes = total;
            this.availableBytes = available;
            this.known = known;
        }

        static Availability unknown() { return new Availability(UNKNOWN, UNKNOWN, false); }
    }

    static final class Options {
        long minDuplicateBytes = DEFAULT_MIN_DUP_BYTES;
        int largestLimit = LARGEST_LIMIT;
        long nowMillis = System.currentTimeMillis();
        Cancellation cancellation = NEVER;
        ProgressListener listener;
        Availability availability = Availability.unknown();
    }

    static final class Report {
        final long physicalBytes, logicalBytes, sparseBytes;
        final int fileCount, dirCount, symlinkCount, otherCount, unknownCount;
        final long sampleTimeMillis;
        final boolean complete, cancelled;
        final List<Item> largest;
        final List<Item> diskImages;
        final List<DuplicateGroup> duplicates;
        final List<HardLinkGroup> hardLinks;
        final List<SimilarGroup> unverifiedCandidates;
        final List<String> unknownPaths;
        final List<String> protectedPaths;
        final long theoreticalReclaimable, safeReclaimable, ownerApprovalReclaimable;
        final long protectedDuplicateBytes;
        final int protectedDuplicateCopies;
        final int sparseSkippedDuplicates;
        final int smallSameSizeFiles;
        final long smallSameSizeBytes;
        final long guestRootPhysical, guestRootLogical;
        final long guestDiskPhysical, guestDiskLogical;
        final long guestMediaPhysical, guestMediaLogical;
        final long guestLogPhysical, guestLogLogical;
        final long hostLogPhysical, hostLogLogical;
        final long cachePhysical, cacheLogical;
        final long cameraResourcePhysical, cameraResourceLogical;
        final long otherPhysical, otherLogical;
        final Availability availability;
        final String note;

        Report(long physicalBytes, long logicalBytes, long sparseBytes,
               int fileCount, int dirCount, int symlinkCount, int otherCount, int unknownCount,
               long sampleTimeMillis, boolean complete, boolean cancelled,
               List<Item> largest, List<Item> diskImages, List<DuplicateGroup> duplicates,
               List<HardLinkGroup> hardLinks, List<SimilarGroup> unverifiedCandidates,
               List<String> unknownPaths, List<String> protectedPaths,
               long theoretical, long safe, long approval, long protectedBytes, int protectedCopies,
               int sparseSkippedDuplicates, int smallSameSizeFiles, long smallSameSizeBytes,
               long guestRootPhysical, long guestRootLogical,
               long guestDiskPhysical, long guestDiskLogical,
               long guestMediaPhysical, long guestMediaLogical,
               long guestLogPhysical, long guestLogLogical,
               long hostLogPhysical, long hostLogLogical,
               long cachePhysical, long cacheLogical,
               long cameraResourcePhysical, long cameraResourceLogical,
               long otherPhysical, long otherLogical,
               Availability availability, String note) {
            this.physicalBytes = physicalBytes;
            this.logicalBytes = logicalBytes;
            this.sparseBytes = sparseBytes;
            this.fileCount = fileCount;
            this.dirCount = dirCount;
            this.symlinkCount = symlinkCount;
            this.otherCount = otherCount;
            this.unknownCount = unknownCount;
            this.sampleTimeMillis = sampleTimeMillis;
            this.complete = complete;
            this.cancelled = cancelled;
            this.largest = largest;
            this.diskImages = diskImages;
            this.duplicates = duplicates;
            this.hardLinks = hardLinks;
            this.unverifiedCandidates = unverifiedCandidates;
            this.unknownPaths = unknownPaths;
            this.protectedPaths = protectedPaths;
            this.theoreticalReclaimable = theoretical;
            this.safeReclaimable = safe;
            this.ownerApprovalReclaimable = approval;
            this.protectedDuplicateBytes = protectedBytes;
            this.protectedDuplicateCopies = protectedCopies;
            this.sparseSkippedDuplicates = sparseSkippedDuplicates;
            this.smallSameSizeFiles = smallSameSizeFiles;
            this.smallSameSizeBytes = smallSameSizeBytes;
            this.guestRootPhysical = guestRootPhysical;
            this.guestRootLogical = guestRootLogical;
            this.guestDiskPhysical = guestDiskPhysical;
            this.guestDiskLogical = guestDiskLogical;
            this.guestMediaPhysical = guestMediaPhysical;
            this.guestMediaLogical = guestMediaLogical;
            this.guestLogPhysical = guestLogPhysical;
            this.guestLogLogical = guestLogLogical;
            this.hostLogPhysical = hostLogPhysical;
            this.hostLogLogical = hostLogLogical;
            this.cachePhysical = cachePhysical;
            this.cacheLogical = cacheLogical;
            this.cameraResourcePhysical = cameraResourcePhysical;
            this.cameraResourceLogical = cameraResourceLogical;
            this.otherPhysical = otherPhysical;
            this.otherLogical = otherLogical;
            this.availability = availability;
            this.note = note;
        }
    }

    /** Android lstat first; POSIX attribute fallback is used only by host-side JVM builds. */
    static final class SystemStat implements StatProvider {
        @Override public Stat lstat(File file) {
            String path = file.getAbsolutePath();
            try {
                StructStat st = Os.lstat(path);
                long physical = st.st_blocks < 0 ? UNKNOWN : safeMultiply(st.st_blocks, BLOCK_BYTES);
                FileType type = fromMode(st.st_mode);
                long logical = st.st_size < 0 ? UNKNOWN : st.st_size;
                return new Stat(type, logical, physical, st.st_ino, st.st_dev, st.st_nlink,
                        st.st_mtime * 1000L, physical != UNKNOWN);
            } catch (ErrnoException e) {
                return Stat.unknown();
            } catch (Throwable notAndroidRuntime) {
                return hostLstat(file);
            }
        }
    }

    static final SystemStat SYSTEM_STAT = new SystemStat();

    private static Stat hostLstat(File file) {
        Path p = file.toPath();
        try {
            Map<String, Object> a = Files.readAttributes(p,
                    "unix:mode,unix:ino,unix:dev,unix:nlink,unix:size",
                    LinkOption.NOFOLLOW_LINKS);
            Number mode = (Number) a.get("mode");
            Number ino = (Number) a.get("ino");
            Number dev = (Number) a.get("dev");
            Number nlink = (Number) a.get("nlink");
            Number size = (Number) a.get("size");
            FileTime mtime = Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS);
            long logical = size == null ? 0L : size.longValue();
            long physical = logical;
            try {
                Object blocks = Files.getAttribute(p, "unix:blocks", LinkOption.NOFOLLOW_LINKS);
                if (blocks instanceof Number) physical = safeMultiply(((Number) blocks).longValue(), BLOCK_BYTES);
            } catch (Exception ignored) {
                // Host JDK on macOS has no unix:blocks view. Android always uses Os.lstat above.
            }
            return new Stat(fromMode(mode == null ? 0 : mode.intValue()), logical, physical,
                    ino == null ? 0 : ino.longValue(), dev == null ? 0 : dev.longValue(),
                    nlink == null ? 1 : nlink.longValue(), mtime.toMillis(), true);
        } catch (Exception e) {
            return Stat.unknown();
        }
    }

    static FileType fromMode(int mode) {
        int fmt = mode & 0170000;
        if (fmt == 0100000) return FileType.REGULAR;
        if (fmt == 0040000) return FileType.DIRECTORY;
        if (fmt == 0120000) return FileType.SYMLINK;
        return FileType.OTHER;
    }

    private static long safeMultiply(long a, long b) {
        if (a <= 0 || b <= 0) return 0L;
        if (a > Long.MAX_VALUE / b) return Long.MAX_VALUE;
        return a * b;
    }

    static Availability readAvailability(File dataRoot) {
        try {
            StatFs fs = new StatFs(dataRoot.getAbsolutePath());
            return new Availability(fs.getTotalBytes(), fs.getAvailableBytes(), true);
        } catch (Throwable unavailableOnHostOrOldApi) {
            return Availability.unknown();
        }
    }

    static Report scan(Context c, Cancellation cancel, ProgressListener listener) {
        File dataRoot = c.getDataDir();
        File filesRoot = c.getFilesDir();
        File home = Kernel.home(c);
        Options o = new Options();
        o.cancellation = cancel == null ? NEVER : cancel;
        o.listener = listener;
        o.availability = readAvailability(dataRoot);
        return scanTree(dataRoot, filesRoot, home, o, SYSTEM_STAT);
    }

    static Report scanTree(File dataRoot, File filesRoot, File home, Options options) {
        return scanTree(dataRoot, filesRoot, home, options, SYSTEM_STAT);
    }

    static Report scanTree(File dataRoot, File filesRoot, File home, Options options, StatProvider stat) {
        Options opts = options == null ? new Options() : options;
        Cancellation cancel = opts.cancellation == null ? NEVER : opts.cancellation;
        StatProvider sp = stat == null ? SYSTEM_STAT : stat;

        final Totals t = new Totals();
        Map<String, HardLinkAccumulator> hardAcc = new LinkedHashMap<String, HardLinkAccumulator>();
        Map<Long, List<Item>> bySize = new HashMap<Long, List<Item>>();
        Map<Long, Integer> smallHistogram = new HashMap<Long, Integer>();
        PriorityQueue<Item> largest = new PriorityQueue<Item>(Math.max(1, opts.largestLimit),
                new Comparator<Item>() {
                    @Override public int compare(Item a, Item b) {
                        return Long.compare(a.physicalBytes, b.physicalBytes);
                    }
                });
        List<Item> diskImages = new ArrayList<Item>();
        List<String> unknownPaths = new ArrayList<String>();

        Deque<Walk> stack = new ArrayDeque<Walk>();
        long visited = 0;
        long lastProgress = 0;
        boolean cancelled = false;

        if (dataRoot != null && dataRoot.exists()) {
            Stat rootStat = sp.lstat(dataRoot);
            if (!rootStat.known) {
                recordUnknown(unknownPaths, rel(dataRoot, dataRoot));
                t.unknownCount++;
            } else {
                record(dataRoot, rootStat, dataRoot, t, hardAcc, bySize, smallHistogram, largest,
                        diskImages, opts);
                if (rootStat.type == FileType.DIRECTORY) stack.push(new Walk(dataRoot, 0));
            }
        }

        while (!stack.isEmpty()) {
            if (cancel.isCancelled()) { cancelled = true; break; }
            Walk w = stack.pop();
            File dir = w.file;
            if (w.depth >= MAX_WALK_DEPTH) {
                recordUnknown(unknownPaths, rel(dataRoot, dir));
                t.unknownCount++;
                continue;
            }
            File[] children = dir.listFiles();
            if (children == null) {
                recordUnknown(unknownPaths, rel(dataRoot, dir));
                t.unknownCount++;
                continue;
            }
            for (int i = children.length - 1; i >= 0; i--) {
                if (cancel.isCancelled()) { cancelled = true; break; }
                File child = children[i];
                Stat cst = sp.lstat(child);
                visited++;
                if (!cst.known) {
                    recordUnknown(unknownPaths, rel(dataRoot, child));
                    t.unknownCount++;
                } else {
                    record(child, cst, dataRoot, t, hardAcc, bySize, smallHistogram, largest,
                            diskImages, opts);
                    if (cst.type == FileType.DIRECTORY) {
                        if (w.depth + 1 >= MAX_WALK_DEPTH) {
                            recordUnknown(unknownPaths, rel(dataRoot, child));
                            t.unknownCount++;
                        } else {
                            stack.push(new Walk(child, w.depth + 1));
                        }
                    }
                }
                if (opts.listener != null && (visited - lastProgress >= 256
                        || System.currentTimeMillis() - lastProgress >= 250)) {
                    lastProgress = visited;
                    opts.listener.onProgress(new Progress(visited, t.fileCount, t.dirCount,
                            t.logicalBytes, t.physicalBytes, rel(dataRoot, child)));
                }
            }
        }
        if (cancel.isCancelled()) cancelled = true;

        List<HardLinkGroup> hardLinks = finishHardLinks(hardAcc);
        for (HardLinkGroup g : hardLinks) t.hardLinks.add(g);

        // Large duplicate candidates: group by exact logical size, then full SHA-256.
        List<DuplicateGroup> duplicates = new ArrayList<DuplicateGroup>();
        List<SimilarGroup> unverified = new ArrayList<SimilarGroup>();
        List<Long> sizes = new ArrayList<Long>(bySize.keySet());
        Collections.sort(sizes);
        for (int si = 0; si < sizes.size() && !cancelled; si++) {
            long size = sizes.get(si);
            List<Item> group = bySize.get(size);
            if (group == null || group.size() < 2) continue;
            if (cancel.isCancelled()) { cancelled = true; break; }
            Map<String, List<Item>> byHash = new LinkedHashMap<String, List<Item>>();
            List<Item> failed = new ArrayList<Item>();
            String failReason = null;
            for (Item it : group) {
                if (cancel.isCancelled()) { cancelled = true; failed.add(it); failReason = "cancelled"; break; }
                try {
                    String h = sha256(it.file, cancel);
                    Stat after = sp.lstat(it.file);
                    if (after == null || !after.known || after.type != FileType.REGULAR
                            || after.logicalBytes != it.logicalBytes
                            || after.mtimeMillis != it.mtimeMillis || after.inode != it.inode) {
                        failed.add(it);
                        failReason = "changed during scan";
                        continue;
                    }
                    List<Item> same = byHash.get(h);
                    if (same == null) { same = new ArrayList<Item>(); byHash.put(h, same); }
                    same.add(it);
                } catch (CancelledException ce) {
                    cancelled = true;
                    failed.add(it);
                    failReason = "cancelled";
                    break;
                } catch (IOException e) {
                    failed.add(it);
                    failReason = "read error or permission denied";
                }
            }
            for (Map.Entry<String, List<Item>> he : byHash.entrySet()) {
                List<Item> same = he.getValue();
                List<Item> distinct = distinctInodes(same);
                if (distinct.size() > 1) {
                    DuplicateGroup dg = makeGroup(he.getKey(), distinct, distinct);
                    duplicates.add(dg);
                    t.theoreticalReclaimable += dg.theoreticalReclaimable;
                    t.safeReclaimable += dg.safeReclaimable;
                    t.ownerApprovalReclaimable += dg.ownerApprovalReclaimable;
                    t.protectedDuplicateBytes += dg.protectedBytes;
                    t.protectedDuplicateCopies += dg.protectedCopies;
                }
            }
            if (!failed.isEmpty()) unverified.add(new SimilarGroup(size, failed,
                    failReason == null ? "not verified" : failReason));
            if (cancelled) {
                for (int j = si + 1; j < sizes.size(); j++) {
                    List<Item> rest = bySize.get(sizes.get(j));
                    if (rest != null && rest.size() > 1) unverified.add(new SimilarGroup(sizes.get(j),
                            rest, "cancelled"));
                }
            }
        }
        // Small files are intentionally not SHA-scanned by default; report their same-size similarity.
        int smallSameSizeFiles = 0;
        long smallSameSizeBytes = 0;
        for (Map.Entry<Long, Integer> e : smallHistogram.entrySet()) {
            if (e.getValue() > 1) {
                smallSameSizeFiles += e.getValue();
                smallSameSizeBytes += safeMultiply(e.getKey(), e.getValue());
            }
        }

        List<Item> largestList = new ArrayList<Item>(largest);
        Collections.sort(largestList, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                int c = Long.compare(b.physicalBytes, a.physicalBytes);
                return c != 0 ? c : a.path.compareTo(b.path);
            }
        });
        Collections.sort(diskImages, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) { return Long.compare(b.logicalBytes, a.logicalBytes); }
        });
        if (diskImages.size() > 10) diskImages = new ArrayList<Item>(diskImages.subList(0, 10));
        Collections.sort(duplicates, new Comparator<DuplicateGroup>() {
            @Override public int compare(DuplicateGroup a, DuplicateGroup b) {
                return Long.compare(b.theoreticalReclaimable, a.theoreticalReclaimable);
            }
        });
        Collections.sort(hardLinks, new Comparator<HardLinkGroup>() {
            @Override public int compare(HardLinkGroup a, HardLinkGroup b) {
                return Long.compare(b.physicalBytes, a.physicalBytes);
            }
        });

        String note = "Physical = st_blocks * 512 with (dev, inode) de-duplication; sparse savings are "
                + "estimated logical - physical and are not reclaimable; full SHA-256 only for same-size "
                + "regular non-sparse files >= " + bytes(opts.minDuplicateBytes) + " (no file-count cap)";
        List<String> protectedPaths = protectedPathList();
        boolean complete = !cancelled && t.unknownCount == 0;
        return new Report(t.physicalBytes, t.logicalBytes, t.sparseBytes,
                t.fileCount, t.dirCount, t.symlinkCount, t.otherCount, t.unknownCount,
                opts.nowMillis, complete, cancelled, largestList, diskImages, duplicates,
                hardLinks, unverified, unknownPaths, protectedPaths,
                t.theoreticalReclaimable, t.safeReclaimable, t.ownerApprovalReclaimable,
                t.protectedDuplicateBytes, t.protectedDuplicateCopies,
                t.sparseSkippedDuplicates, smallSameSizeFiles, smallSameSizeBytes,
                t.guestRootPhysical, t.guestRootLogical, t.guestDiskPhysical, t.guestDiskLogical,
                t.guestMediaPhysical, t.guestMediaLogical, t.guestLogPhysical, t.guestLogLogical,
                t.hostLogPhysical, t.hostLogLogical, t.cachePhysical, t.cacheLogical,
                t.cameraResourcePhysical, t.cameraResourceLogical, t.otherPhysical, t.otherLogical,
                opts.availability == null ? Availability.unknown() : opts.availability, note);
    }

    private static final class Walk {
        final File file; final int depth;
        Walk(File file, int depth) { this.file = file; this.depth = depth; }
    }

    private static final class HardLinkAccumulator {
        final long inode, device, linkCount, physical, logical;
        final List<Item> links = new ArrayList<Item>();
        HardLinkAccumulator(Item first) {
            inode = first.inode; device = first.device; linkCount = first.linkCount;
            physical = first.physicalBytes; logical = first.logicalBytes; links.add(first);
        }
        void add(Item link) { links.add(link); }
    }

    private static final class Totals {
        long physicalBytes, logicalBytes, sparseBytes;
        int fileCount, dirCount, symlinkCount, otherCount, unknownCount;
        long guestRootPhysical, guestRootLogical, guestDiskPhysical, guestDiskLogical;
        long guestMediaPhysical, guestMediaLogical, guestLogPhysical, guestLogLogical;
        long hostLogPhysical, hostLogLogical, cachePhysical, cacheLogical;
        long cameraResourcePhysical, cameraResourceLogical, otherPhysical, otherLogical;
        long theoreticalReclaimable, safeReclaimable, ownerApprovalReclaimable;
        long protectedDuplicateBytes; int protectedDuplicateCopies;
        int sparseSkippedDuplicates;
        final List<HardLinkGroup> hardLinks = new ArrayList<HardLinkGroup>();
    }

    private static void record(File f, Stat st, File dataRoot, Totals t,
                               Map<String, HardLinkAccumulator> hardAcc,
                               Map<Long, List<Item>> bySize, Map<Long, Integer> smallHist,
                               PriorityQueue<Item> largest, List<Item> diskImages, Options opts) {
        String rel = rel(dataRoot, f);
        Category cat = category(rel);
        boolean isDir = st.type == FileType.DIRECTORY;
        boolean isReg = st.type == FileType.REGULAR;
        if (isDir) t.dirCount++;
        else if (isReg) t.fileCount++;
        else if (st.type == FileType.SYMLINK) t.symlinkCount++;
        else t.otherCount++;

        long logical = st.logicalBytes;
        long physical = st.physicalBytes;
        long sparse = 0L;
        if (isReg && logical >= 0 && physical >= 0 && logical > physical) sparse = logical - physical;
        boolean protectedData = isProtectedPath(f.getAbsolutePath())
                || cat == Category.GUEST_ROOT_OTHER || cat == Category.GUEST_MEDIA
                || cat == Category.GUEST_LOG || cat == Category.GUEST_DISK;
        boolean safeWhitelist = isSafeDuplicatePath(rel) && !protectedData;
        Item it = new Item(f, rel, logical, physical, sparse, st.linkCount, st.inode, st.device,
                st.mtimeMillis, st.type, cat, st.known, protectedData, safeWhitelist);

        boolean counted = true;
        if (isReg && st.known && st.linkCount > 1) {
            String key = st.device + ":" + st.inode;
            HardLinkAccumulator acc = hardAcc.get(key);
            if (acc != null) {
                acc.add(it);
                counted = false;
            } else {
                hardAcc.put(key, new HardLinkAccumulator(it));
            }
        }
        if (counted && st.known) {
            if (logical >= 0) t.logicalBytes += logical;
            if (physical >= 0) {
                t.physicalBytes += physical;
                if (sparse > 0) t.sparseBytes += sparse;
            }
            addCategory(t, cat, physical, logical, st.known);
            if (isReg && physical >= 0) {
                if (largest.size() < Math.max(1, opts.largestLimit)) largest.add(it);
                else if (physical > largest.peek().physicalBytes) {
                    largest.poll(); largest.add(it);
                }
                if (cat == Category.GUEST_DISK) diskImages.add(it);
            }
        }
        if (isReg && counted && st.known && logical >= 0 && physical >= 0) {
            if (sparse > 0) {
                if (logical >= opts.minDuplicateBytes) t.sparseSkippedDuplicates++;
            } else if (logical >= opts.minDuplicateBytes) {
                List<Item> l = bySize.get(logical);
                if (l == null) { l = new ArrayList<Item>(); bySize.put(logical, l); }
                l.add(it);
            } else if (logical > 0) {
                Integer prev = smallHist.get(logical);
                smallHist.put(logical, prev == null ? 1 : prev + 1);
            }
        }
    }

    private static void addCategory(Totals t, Category cat, long physical, long logical, boolean known) {
        switch (cat) {
            case GUEST_ROOT_OTHER:
                t.guestRootPhysical += physical; t.guestRootLogical += logical; break;
            case GUEST_MEDIA:
                t.guestMediaPhysical += physical; t.guestMediaLogical += logical;
                t.guestRootPhysical += physical; t.guestRootLogical += logical; break;
            case GUEST_LOG:
                t.guestLogPhysical += physical; t.guestLogLogical += logical;
                t.guestRootPhysical += physical; t.guestRootLogical += logical; break;
            case GUEST_DISK:
                t.guestDiskPhysical += physical; t.guestDiskLogical += logical; break;
            case HOST_LOG:
                t.hostLogPhysical += physical; t.hostLogLogical += logical; break;
            case CACHE:
                t.cachePhysical += physical; t.cacheLogical += logical; break;
            case CAMERA_RESOURCE:
                t.cameraResourcePhysical += physical; t.cameraResourceLogical += logical; break;
            default:
                t.otherPhysical += physical; t.otherLogical += logical; break;
        }
    }

    private static List<HardLinkGroup> finishHardLinks(Map<String, HardLinkAccumulator> accs) {
        List<HardLinkGroup> out = new ArrayList<HardLinkGroup>();
        for (HardLinkAccumulator a : accs.values()) {
            if (a.links.size() > 1) out.add(new HardLinkGroup(a.inode, a.device, a.linkCount,
                    a.physical, a.logical, a.links));
        }
        return out;
    }

    private static List<Item> distinctInodes(List<Item> items) {
        List<Item> out = new ArrayList<Item>();
        Map<String, Boolean> seen = new HashMap<String, Boolean>();
        for (Item it : items) {
            String key = it.device + ":" + it.inode;
            if (!seen.containsKey(key)) { seen.put(key, Boolean.TRUE); out.add(it); }
        }
        return out;
    }

    /** Build a duplicate group from distinct inodes that share a complete SHA-256. */
    private static DuplicateGroup makeGroup(String sha, List<Item> copies, List<Item> distinct) {
        long sumPhysical = 0L, minPhysical = Long.MAX_VALUE, maxPhysical = 0L;
        long protectedBytes = 0L; int protectedCopies = 0;
        long safeSum = 0L, safeMax = 0L; int safeCount = 0;
        long ownerSum = 0L, ownerMax = 0L; int ownerCount = 0;
        for (Item it : distinct) {
            long ph = it.physicalBytes < 0 ? 0L : it.physicalBytes;
            sumPhysical += ph;
            if (ph < minPhysical) minPhysical = ph;
            if (ph > maxPhysical) maxPhysical = ph;
            if (it.protectedData) {
                protectedBytes += ph; protectedCopies++;
            } else if (it.safeDuplicateWhitelist) {
                safeSum += ph; safeCount++; if (ph > safeMax) safeMax = ph;
            } else {
                ownerSum += ph; ownerCount++; if (ph > ownerMax) ownerMax = ph;
            }
        }
        long theoretical = Math.max(0L, sumPhysical - (minPhysical == Long.MAX_VALUE ? 0 : minPhysical));
        long safeReclaim, approvalReclaim;
        if (protectedCopies > 0) {
            // A protected copy must remain; every unprotected copy is removable after approval.
            safeReclaim = safeSum;
            approvalReclaim = ownerSum;
        } else if (safeCount > 0) {
            // Keep one safe copy so at least one copy remains; choose the largest block copy as the
            // conservative keeper for the safe estimate.
            safeReclaim = Math.max(0L, safeSum - safeMax);
            approvalReclaim = ownerSum;
        } else {
            safeReclaim = 0L;
            approvalReclaim = Math.max(0L, ownerSum - (ownerCount > 0 ? ownerMax : 0L));
        }
        return new DuplicateGroup(sha, copies.get(0).logicalBytes, copies, theoretical,
                safeReclaim, approvalReclaim, protectedBytes, protectedCopies);
    }

    private static void recordUnknown(List<String> paths, String rel) {
        if (paths.size() < 20) paths.add(rel);
    }

    /** Top-level path classification used for grouped display totals. */
    static Category category(String rel) {
        String r = normRel(rel);
        if (r.equals("files/ios18/root") || r.startsWith("files/ios18/root/")) {
            if (r.startsWith("files/ios18/root/private/var/mobile/Media")) return Category.GUEST_MEDIA;
            if (r.startsWith("files/ios18/root/private/var/log")
                    || r.startsWith("files/ios18/root/var/log")) return Category.GUEST_LOG;
            return Category.GUEST_ROOT_OTHER;
        }
        if (r.equals("files/ios18/disks") || r.startsWith("files/ios18/disks/")) return Category.GUEST_DISK;
        if (r.equals("cache") || r.startsWith("cache/")) return Category.CACHE;
        if (r.equals("files/camera-provider") || r.startsWith("files/camera-provider/")
                || r.equals("files/camera-capabilities.json")) return Category.CAMERA_RESOURCE;
        if (r.startsWith("files/logs/") || r.startsWith("files/ios18/logs/")
                || r.startsWith("logs/") || r.equals("files/logs")) return Category.HOST_LOG;
        if (r.matches("files/ios18/[^/]+\\.log")) return Category.HOST_LOG;
        return Category.OTHER_RUNTIME;
    }

    static String rel(File root, File f) {
        if (root == null || f == null) return f == null ? "" : f.getName();
        String r = root.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (p.equals(r)) return ".";
        if (p.startsWith(r + File.separator)) return normRel(p.substring(r.length() + 1));
        return f.getName();
    }

    private static String normRel(String rel) {
        if (rel == null) return "";
        String r = rel.replace('\\', '/');
        while (r.startsWith("/")) r = r.substring(1);
        return r;
    }

    /** Legacy/expanded protected path rules used by LogCenter and the storage scanner. */
    static boolean isProtectedPath(String p) {
        if (p == null) return true;
        String s = p.replace('\\', '/');
        if (!s.startsWith("/")) s = "/" + s;
        return s.contains("/root/private/var/mobile/Media/")
                || s.contains("/root/private/var/containers/")
                || s.contains("/experimental-test-root/")
                || s.contains("/experimental-test-home/")
                || s.contains("/DCIM/") || s.contains("/PhotoData/")
                || s.contains("/files/ios18/root/") || s.endsWith("/files/ios18/root")
                || s.contains("/files/ios18/disks/") || s.endsWith("/files/ios18/disks")
                || s.endsWith(".apk") || s.endsWith(".jks") || s.endsWith(".keystore")
                || s.endsWith(".bundle")
                || s.contains("/ios18-audit/") || s.contains("/reports/")
                || s.contains("/evidence/") || s.contains("/.git/")
                || s.endsWith("/.git");
    }

    /** Only temporary cache and safe log backups are eligible for the safe duplicate bucket. */
    static boolean isSafeDuplicatePath(String rel) {
        String r = normRel(rel);
        return r.equals("cache") || r.startsWith("cache/")
                || r.equals("files/logs") || r.startsWith("files/logs/");
    }

    static List<String> protectedPathList() {
        List<String> out = new ArrayList<String>();
        out.add("files/ios18/root — 正式 Guest root（永久受保护）");
        out.add("files/ios18/root/private/var/mobile/Media — Guest 媒体与 DCIM（永久受保护）");
        out.add("files/ios18/disks — Guest 磁盘镜像（受保护）");
        out.add("APK / keystore / Git bundle / reports / evidence（受保护）");
        out.add("已删除的 experimental-test-root 不参与当前统计，也不会列为可回收对象");
        return out;
    }

    static long physicalSize(File f) {
        Stat st = SYSTEM_STAT.lstat(f);
        return st.known ? st.physicalBytes : UNKNOWN;
    }

    static String sha256(File f) throws IOException {
        return sha256(f, NEVER);
    }

    /** Complete streaming SHA-256 with cancellation; never reads the whole file into memory. */
    static String sha256(File f, Cancellation cancel) throws IOException {
        if (cancel != null && cancel.isCancelled()) throw new CancelledException();
        if (!Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return null;
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        byte[] buf = new byte[HASH_BUFFER_BYTES];
        try (FileInputStream in = new FileInputStream(f)) {
            for (int n; (n = in.read(buf)) > 0; ) {
                if (cancel != null && cancel.isCancelled()) throw new CancelledException();
                md.update(buf, 0, n);
            }
        }
        StringBuilder s = new StringBuilder(64);
        for (byte b : md.digest()) s.append(String.format(Locale.ROOT, "%02x", b));
        return s.toString();
    }

    static String bytes(long b) {
        if (b < 0) return "UNKNOWN";
        if (b >= 1L << 30) return String.format(Locale.ROOT, "%.2f GiB", b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.ROOT, "%.1f MiB", b / (double) (1L << 20));
        if (b >= 1L << 10) return String.format(Locale.ROOT, "%.1f KiB", b / (double) (1L << 10));
        return b + " B";
    }

    // ---- scan cache ----

    static final class ScanCache {
        private Report report;
        private String fingerprint;
        private long storedAt;

        synchronized Report get(String fp, long now) {
            if (!cacheable(report) || fp == null || !fp.equals(fingerprint)) return null;
            long age = now - storedAt;
            if (age < 0 || age > CACHE_TTL_MS) return null;
            return report;
        }

        synchronized void put(String fp, Report r) {
            if (fp == null || !cacheable(r)) return;
            report = r;
            fingerprint = fp;
            storedAt = System.currentTimeMillis();
        }

        synchronized void invalidate() {
            report = null;
            fingerprint = null;
            storedAt = 0L;
        }

        synchronized long storedAt() { return storedAt; }
    }

    static final ScanCache CACHE = new ScanCache();

    /** Cancelled, incomplete, or UNKNOWN scans must never be served as a complete cached result. */
    static boolean cacheable(Report r) {
        return r != null && !r.cancelled && r.complete && r.unknownCount == 0;
    }

    /**
     * Stores a finished scan only when its start and end fingerprints match and the report is
     * complete. Runtime noise ignored by the fingerprint does not prevent reuse; a stable data
     * change during the scan does.
     */
    static boolean cacheCompletedScan(String startFp, String endFp, Report r) {
        if (startFp == null || endFp == null || !startFp.equals(endFp) || !cacheable(r)) return false;
        CACHE.put(endFp, r);
        return true;
    }

    static String fingerprint(Context c) {
        if (c == null) return "null";
        return fingerprintFiles(c.getDataDir(), c.getFilesDir(), Kernel.home(c));
    }

    /**
     * Stable metadata fingerprint for the scan cache. It deliberately does not include the direct
     * mtime of {@code files/ios18}: an active Guest updates that directory every few seconds via
     * runtime files such as {@code cellular-state} and {@code .ikernel-shm}. Those runtime names
     * are ignored at the home level, while stable home entries (root, disks, firmware, configs)
     * and the other scan anchors remain covered. Symlinks are inspected without following them.
     */
    static String fingerprintFiles(File dataRoot, File filesRoot, File home) {
        StringBuilder sb = new StringBuilder();
        appendFingerprintPath(sb, "data", dataRoot, true, 64, null, false);
        // files/ios18 mtime is runtime noise; exclude only the directory entry itself here.
        appendFingerprintPath(sb, "files", filesRoot, true, 64, "ios18", false);
        appendHomeFingerprint(sb, home);
        appendFingerprintPath(sb, "root", child(home, "root"), true, 64, null, false);
        appendFingerprintPath(sb, "disks", child(home, "disks"), true, 64, null, false);
        appendFingerprintPath(sb, "firmware", child(home, "firmware"), false, 64, null, false);
        appendFingerprintPath(sb, "test-home", child(home, "experimental-test-home"), true, 64, null, false);
        appendFingerprintPath(sb, "logs", child(filesRoot, "logs"), true, 64, null, false);
        appendFingerprintPath(sb, "camera-provider", child(filesRoot, "camera-provider"), true, 64, null, false);
        appendFingerprintPath(sb, "cache", child(dataRoot, "cache"), true, 64, null, false);
        File dcim = child(child(child(child(child(child(home, "root"), "private"), "var"), "mobile"), "Media"), "DCIM");
        appendFingerprintPath(sb, "dcim", dcim, false, 64, null, false);
        appendFingerprintPath(sb, "dcim-100apple", child(dcim, "100APPLE"), true, 64, null, false);
        return sha256Hex(sb.toString()) + ":" + sb.length();
    }

    private static File child(File parent, String name) {
        return parent == null ? null : new File(parent, name);
    }

    /** Runtime files written continuously by a live Guest; they are not stable data anchors. */
    private static boolean ignoredHomeRuntimeName(String name) {
        if (name == null) return false;
        return ".ikernel-shm".equals(name)
                || "cellular-state".equals(name)
                || "gpu".equals(name)
                || "panel.port".equals(name)
                || name.endsWith(".sock")
                || name.endsWith(".log")
                || name.endsWith(".pid")
                || name.endsWith(".tmp")
                || name.endsWith(".shm");
    }

    private static void appendHomeFingerprint(StringBuilder sb, File home) {
        if (home == null) {
            sb.append("home|absent\n");
            return;
        }
        BasicFileAttributes a = attributesNoFollow(home);
        if (a == null) {
            sb.append("home|unreadable\n");
            return;
        }
        // Do not include home.lastModified() or home.size(): the Guest updates the directory on
        // every runtime write. Only existence/type and stable direct entries are part of the key.
        sb.append("home|").append(typeOf(a)).append("\n");
        if (a.isDirectory() && !a.isSymbolicLink()) {
            appendChildrenFingerprint(sb, "home", home, 256, null, true);
        }
    }

    private static void appendFingerprintPath(StringBuilder sb, String label, File f,
                                              boolean includeChildren, int childLimit,
                                              String skipChild, boolean filterHomeNoise) {
        if (f == null) {
            sb.append(label).append("|absent\n");
            return;
        }
        BasicFileAttributes a = attributesNoFollow(f);
        if (a == null) {
            sb.append(label).append("|unreadable\n");
            return;
        }
        sb.append(label).append('|').append(typeOf(a)).append('|')
                .append(a.size()).append('|').append(a.lastModifiedTime().toMillis()).append('\n');
        if (includeChildren && a.isDirectory() && !a.isSymbolicLink()) {
            appendChildrenFingerprint(sb, label, f, childLimit, skipChild, filterHomeNoise);
        }
    }

    private static void appendChildrenFingerprint(StringBuilder sb, String label, File dir,
                                                  int limit, String skipChild,
                                                  boolean filterHomeNoise) {
        File[] raw = dir.listFiles();
        if (raw == null) {
            sb.append("  ").append(label).append("|children-unreadable\n");
            return;
        }
        List<File> kids = new ArrayList<File>();
        for (File k : raw) {
            if (k == null) continue;
            String name = k.getName();
            if (skipChild != null && skipChild.equals(name)) continue;
            if (filterHomeNoise && ignoredHomeRuntimeName(name)) continue;
            kids.add(k);
        }
        Collections.sort(kids, new Comparator<File>() {
            @Override public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        if (kids.size() > limit) {
            sb.append("  ").append(label).append("|too-many|").append(kids.size()).append('\n');
            return;
        }
        for (File k : kids) {
            BasicFileAttributes a = attributesNoFollow(k);
            sb.append("  ").append(k.getName()).append('|');
            if (a == null) {
                sb.append("unreadable\n");
                continue;
            }
            // NOFOLLOW metadata only: a symlink never contributes its target's state.
            sb.append(typeOf(a)).append('|').append(a.size()).append('|')
                    .append(a.lastModifiedTime().toMillis()).append('\n');
        }
    }

    private static BasicFileAttributes attributesNoFollow(File f) {
        try {
            return Files.readAttributes(f.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (Exception e) {
            return null;
        }
    }

    private static char typeOf(BasicFileAttributes a) {
        if (a.isSymbolicLink()) return 'L';
        if (a.isDirectory()) return 'D';
        if (a.isRegularFile()) return 'F';
        return 'O';
    }

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b));
            return out.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
