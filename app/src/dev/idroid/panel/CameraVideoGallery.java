// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * R117.6: mirrors Guest Camera.app QuickTime videos (DCIM/100APPLE/IMG_*.MOV) into
 * Android's video MediaStore under DCIM/Camera/F18droid.  The MOV bytes are kept
 * exactly as written by Guest AVAssetWriter; the container is validated before insert
 * and never renamed to .mp4 or relabelled as image/jpeg.
 */
final class CameraVideoGallery {
    static final String TAG = "iDroidCameraVideo";
    static final String PREFS = CameraGallery.PREFS;
    static final String SYNC_KEY = CameraGallery.SYNC_KEY;
    static final String DEDUP_KEY = "camera_video_gallery_capture_ids";
    static final String RELATIVE_PATH = "DCIM/Camera/F18droid";
    static final String MIME_QUICKTIME = "video/quicktime";
    static final String MIME_MP4 = "video/mp4";
    static final long APPLE_EPOCH_OFFSET_SECONDS = 2082844800L;
    static final long POLL_MS = 1500L;
    static final long MIN_STABLE_BYTES = 1024L;

    private static final Object LOCK = new Object();
    private static final Set<String> IN_FLIGHT = new HashSet<>();
    private static ScheduledExecutorService watcher;
    private static Context watchContext;
    private static File watchHome;
    private static final Map<String, Long> lastSizes = new HashMap<>();

    interface Sink {
        String insertPending(String displayName, String relativePath, String mimeType,
                             long dateTakenMillis, long durationMs, int width, int height) throws Exception;
        void write(String uri, byte[] mov) throws Exception;
        void verify(String uri, long expectedBytes, String expectedSha256) throws Exception;
        void commit(String uri) throws Exception;
        void delete(String uri);
    }

    interface Dedup {
        boolean seen(String captureId);
        void record(String captureId, String uri);
    }

    static final class MovFormatException extends Exception {
        MovFormatException(String message) { super(message); }
    }

    static final class MovInfo {
        String mimeType;
        long durationMs;
        long creationTimeMs;
        int width;
        int height;
        int sampleCount;
        int keyframeCount;
        int sampleTableEntries;
        int chunkCount;
        String majorBrand;
        String sampleEntry;
        int avcProfile;
        int avcLevel;
        int spsCount;
        int ppsCount;
        int lengthSize;
        String firstError;
        int rotationDegrees;   // Android clockwise display rotation from tkhd matrix (0/90/180/270)

        boolean valid() { return firstError == null; }
    }

    static final class Result {
        final boolean ok;
        final boolean skipped;
        final String reason;
        final String captureId;
        final String uri;
        final String displayName;
        final long bytes;
        final String sourceSha256;
        final String gallerySha256;
        final MovInfo info;

        Result(boolean ok, boolean skipped, String reason, String captureId, String uri,
               String displayName, long bytes, String sourceSha256, String gallerySha256,
               MovInfo info) {
            this.ok = ok;
            this.skipped = skipped;
            this.reason = reason;
            this.captureId = captureId;
            this.uri = uri;
            this.displayName = displayName;
            this.bytes = bytes;
            this.sourceSha256 = sourceSha256;
            this.gallerySha256 = gallerySha256;
            this.info = info;
        }
    }

    private CameraVideoGallery() {}

    static boolean isSyncEnabled(Context context) {
        if (context == null) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(SYNC_KEY, true);
    }

    /** Starts (or keeps) the daemon watcher over Guest DCIM.  Safe to call repeatedly. */
    static void start(Context context, File home) {
        if (context == null || home == null) return;
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        synchronized (LOCK) {
            watchContext = app;
            watchHome = new File(home, "root/var/mobile/Media/DCIM");
            if (watcher != null && !watcher.isShutdown()) return;
            watcher = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "F18droidCameraVideo");
                t.setDaemon(true);
                return t;
            });
            watcher.scheduleWithFixedDelay(CameraVideoGallery::pollOnce, 2000L, POLL_MS, TimeUnit.MILLISECONDS);
        }
    }

    static void stop() {
        ScheduledExecutorService old;
        synchronized (LOCK) {
            old = watcher;
            watcher = null;
            lastSizes.clear();
        }
        if (old != null) old.shutdownNow();
    }

    /** One polling pass; visible for deterministic host tests. */
    static void pollOnce() {
        Context c;
        File dir;
        synchronized (LOCK) {
            c = watchContext;
            dir = watchHome;
        }
        if (c == null || dir == null || !dir.isDirectory()) return;
        // Guest Live pairs (same-stem IMG_*.JPG + IMG_*.MOV) sync as ONE Android Motion Photo.
        MotionPhotoGallery.pollOnce(c, dir);
        List<File> files = new ArrayList<>();
        collectMovs(dir, files, 0);
        for (File f : files) {
            try {
                mirrorFile(c, f);
            } catch (Exception e) {
                Log.w(TAG, "video poll failed " + f + ": " + e);
            }
        }
    }

    private static void collectMovs(File dir, List<File> out, int depth) {
        if (depth > 3) return;
        File[] entries = dir.listFiles();
        if (entries == null) return;
        for (File f : entries) {
            if (f.isDirectory()) collectMovs(f, out, depth + 1);
            else if (f.getName().toLowerCase(Locale.US).endsWith(".mov")
                    && !MotionPhotoGallery.hasPairedJpeg(f)) out.add(f);
        }
    }

    private static void mirrorFile(Context c, File file) throws IOException {
        String path = file.getAbsolutePath();
        long len = file.length();
        Long previous;
        synchronized (LOCK) { previous = lastSizes.put(path, len); }
        if (len < MIN_STABLE_BYTES || previous == null || previous != len) return;
        if (!isSyncEnabled(c)) return;
        byte[] mov = readFile(file);
        Result r = mirrorMov(mov, file.getName(), file.lastModified(), true,
                new MediaStoreVideoSink(c), new PrefsDedup(c));
        if (r.ok) {
            Log.i(TAG, "video synced " + r.displayName + " -> " + r.uri
                    + " bytes=" + r.bytes + " durationMs=" + r.info.durationMs
                    + " " + r.info.width + "x" + r.info.height);
        } else if (!r.skipped) {
            Log.w(TAG, "video not synced " + file.getName() + " reason=" + r.reason
                    + (r.info != null && r.info.firstError != null ? " detail=" + r.info.firstError : ""));
        }
    }

    private static byte[] readFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(f.length(), 32L * 1024 * 1024));
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    static Result mirrorMov(Context context, byte[] mov, String sourceName, long fallbackDateMillis) {
        if (context == null) {
            return new Result(false, false, "no_context", null, null, sourceName,
                    mov == null ? 0 : mov.length, mov == null ? null : sha256(mov), null, null);
        }
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        return mirrorMov(mov, sourceName, fallbackDateMillis, isSyncEnabled(app),
                new MediaStoreVideoSink(app), new PrefsDedup(app));
    }

    static Result mirrorMov(byte[] mov, String sourceName, long fallbackDateMillis, boolean enabled,
                            Sink sink, Dedup dedup) {
        MovInfo info = new MovInfo();
        int sourceLen = mov == null ? 0 : mov.length;
        String sourceSha = mov == null ? null : sha256(mov);
        if (!validateMov(mov, info)) {
            return new Result(false, false, "invalid_mov:" + info.firstError, null, null,
                    sourceName, sourceLen, sourceSha, null, info);
        }
        String captureId = "vid-" + sourceSha;
        if (!enabled) {
            return new Result(false, true, "sync_disabled", captureId, null, sourceName,
                    sourceLen, sourceSha, null, info);
        }
        synchronized (LOCK) {
            if (dedup.seen(captureId) || IN_FLIGHT.contains(captureId)) {
                return new Result(false, true, "duplicate_capture", captureId, null, sourceName,
                        sourceLen, sourceSha, null, info);
            }
            IN_FLIGHT.add(captureId);
        }
        String uri = null;
        String displayName = safeDisplayName(sourceName);
        long dateTaken = info.creationTimeMs > 0 ? info.creationTimeMs : fallbackDateMillis;
        if (dateTaken <= 0) dateTaken = System.currentTimeMillis();
        try {
            uri = sink.insertPending(displayName, RELATIVE_PATH, info.mimeType,
                    dateTaken, info.durationMs, info.width, info.height);
            if (uri == null || uri.isEmpty()) throw new IOException("MediaStore video insert returned null");
            sink.write(uri, mov);
            sink.verify(uri, mov.length, sourceSha);
            sink.commit(uri);
            synchronized (LOCK) { dedup.record(captureId, uri); }
            return new Result(true, false, "ok", captureId, uri, displayName, mov.length,
                    sourceSha, sourceSha, info);
        } catch (Exception e) {
            if (uri != null) sink.delete(uri);
            Log.w(TAG, "video gallery save failed captureId=" + captureId
                    + " reason=" + e.getClass().getSimpleName() + ": " + e.getMessage());
            return new Result(false, false, "save_failed:" + e.getClass().getSimpleName(),
                    captureId, null, displayName, sourceLen, sourceSha, null, info);
        } finally {
            synchronized (LOCK) { IN_FLIGHT.remove(captureId); }
        }
    }

    private static String safeDisplayName(String name) {
        String n = name == null ? "" : new File(name).getName();
        if (n.isEmpty()) n = "IMG_MOV.MOV";
        if (!n.toLowerCase(Locale.US).endsWith(".mov")) n += ".MOV";
        return n;
    }

    /** Validates QuickTime/ISO BMFF structure of a Camera.app MOV before Android sync. */
    static boolean validateMov(byte[] mov, MovInfo out) {
        try {
            inspect(mov, out);
            return true;
        } catch (MovFormatException e) {
            out.firstError = e.getMessage();
            return false;
        }
    }

    static MovInfo inspect(byte[] mov, MovInfo out) throws MovFormatException {
        if (mov == null || mov.length < 16) throw new MovFormatException("file shorter than ftyp");
        ByteBuffer buf = ByteBuffer.wrap(mov).order(ByteOrder.BIG_ENDIAN);
        int len = mov.length;
        int pos = 0;
        boolean sawFtyp = false, sawMdat = false, sawMoov = false;
        int mdatStart = -1, mdatEnd = -1, moovStart = -1, moovEnd = -1;
        String major = null;
        while (pos < len) {
            if (len - pos < 8) throw new MovFormatException("truncated atom header at " + pos);
            long size = buf.getInt(pos) & 0xFFFFFFFFL;
            String type = fourcc(buf, pos + 4);
            int header = 8;
            if (size == 1) {
                if (len - pos < 16) throw new MovFormatException("truncated largesize atom " + type);
                size = buf.getLong(pos + 8);
                header = 16;
            } else if (size == 0) {
                size = len - pos;
            }
            if (size < header || size > len - pos)
                throw new MovFormatException("bad atom size " + size + " for '" + type + "' at " + pos);
            int end = pos + (int) size;
            if (!sawFtyp) {
                if (!"ftyp".equals(type)) throw new MovFormatException("first atom is '" + type + "', not ftyp");
                if (size < 16) throw new MovFormatException("ftyp too short at " + pos);
                sawFtyp = true;
                major = fourcc(buf, pos + 8);
                out.majorBrand = major;
                out.mimeType = "qt  ".equals(major) ? MIME_QUICKTIME
                        : ("isom".equals(major) || "mp41".equals(major) || "mp42".equals(major)
                        || "M4V ".equals(major) || "avc1".equals(major)) ? MIME_MP4
                        : "qt  ".equals(major) ? MIME_QUICKTIME : null;
                if (out.mimeType == null)
                    throw new MovFormatException("unsupported ftyp major brand '" + major + "'");
            } else if ("mdat".equals(type)) {
                if (sawMdat) throw new MovFormatException("duplicate mdat at " + pos);
                sawMdat = true;
                mdatStart = pos;
                mdatEnd = end;
            } else if ("moov".equals(type)) {
                if (sawMoov) throw new MovFormatException("duplicate moov at " + pos);
                sawMoov = true;
                moovStart = pos;
                moovEnd = end;
            }
            pos = end;
        }
        if (!sawFtyp) throw new MovFormatException("missing ftyp atom");
        if (!sawMdat) throw new MovFormatException("missing mdat atom");
        if (!sawMoov) throw new MovFormatException("missing moov atom");
        if (moovStart >= mdatStart && moovStart < mdatEnd)
            throw new MovFormatException("moov overlaps mdat");
        parseMoov(buf, moovStart + 8, moovEnd, mdatStart + 8, mdatEnd, out);
        if (out.durationMs <= 0) throw new MovFormatException("mvhd/mdhd duration is zero");
        return out;
    }

    private static void parseMoov(ByteBuffer buf, int start, int end, int mdatPayloadStart,
                                  int mdatEnd, MovInfo out) throws MovFormatException {
        int p = start;
        boolean sawMvhd = false, sawVideo = false;
        while (p < end) {
            long[] b = box(buf, p, end, "moov");
            String type = fourcc(buf, p + 4);
            int payload = p + 8;
            int boxEnd = p + (int) b[0];
            if ("mvhd".equals(type)) {
                sawMvhd = true;
                parseMvhd(buf, payload, boxEnd, out);
            } else if ("trak".equals(type)) {
                if (parseTrakIfVideo(buf, payload, boxEnd, mdatPayloadStart, mdatEnd, out)) sawVideo = true;
            }
            p = boxEnd;
        }
        if (!sawMvhd) throw new MovFormatException("moov missing mvhd");
        if (!sawVideo) throw new MovFormatException("moov has no video trak");
    }

    private static void parseMvhd(ByteBuffer buf, int p, int end, MovInfo out) throws MovFormatException {
        if (end - p < 20) throw new MovFormatException("mvhd too short");
        int version = buf.get(p) & 0xFF;
        long timescale, duration, creationSec;
        if (version == 1) {
            if (end - p < 32) throw new MovFormatException("mvhd v1 too short");
            creationSec = buf.getLong(p + 4);
            timescale = buf.getInt(p + 20) & 0xFFFFFFFFL;
            duration = buf.getLong(p + 24);
        } else {
            creationSec = buf.getInt(p + 4) & 0xFFFFFFFFL;
            timescale = buf.getInt(p + 12) & 0xFFFFFFFFL;
            duration = buf.getInt(p + 16) & 0xFFFFFFFFL;
        }
        if (timescale == 0) throw new MovFormatException("mvhd timescale is zero");
        if (duration <= 0) throw new MovFormatException("mvhd duration is zero");
        out.durationMs = duration * 1000L / timescale;
        long unix = creationSec - APPLE_EPOCH_OFFSET_SECONDS;
        if (unix > 946684800L && unix < 4102444800L) out.creationTimeMs = unix * 1000L;
    }

    private static boolean parseTrakIfVideo(ByteBuffer buf, int p, int end, int mdatPayloadStart,
                                            int mdatEnd, MovInfo out) throws MovFormatException {
        int q = p;
        boolean video = false;
        long trackDurationMs = 0;
        int mdia = -1, mdiaEnd = -1;
        int tkhd = -1, tkhdEnd = -1;
        while (q < end) {
            long[] b = box(buf, q, end, "trak");
            String type = fourcc(buf, q + 4);
            int payload = q + 8;
            int boxEnd = q + (int) b[0];
            if ("mdia".equals(type)) { mdia = payload; mdiaEnd = boxEnd; }
            else if ("tkhd".equals(type)) { tkhd = payload; tkhdEnd = boxEnd; }
            q = boxEnd;
        }
        if (mdia < 0) return false;
        int r = mdia;
        int minf = -1, minfEnd = -1;
        while (r < mdiaEnd) {
            long[] b = box(buf, r, mdiaEnd, "mdia");
            String type = fourcc(buf, r + 4);
            int payload = r + 8;
            int boxEnd = r + (int) b[0];
            if ("hdlr".equals(type)) {
                if (boxEnd - payload < 12) throw new MovFormatException("hdlr too short");
                String handler = fourcc(buf, payload + 8);
                if ("vide".equals(handler)) video = true;
            } else if ("mdhd".equals(type)) {
                trackDurationMs = parseMdhd(buf, payload, boxEnd);
            } else if ("minf".equals(type)) {
                minf = payload;
                minfEnd = boxEnd;
            }
            r = boxEnd;
        }
        if (!video || minf < 0) return false;
        if (tkhd >= 0) out.rotationDegrees = parseTkhdRotation(buf, tkhd, tkhdEnd);
        int stbl = -1, stblEnd = -1;
        int s = minf;
        while (s < minfEnd) {
            long[] b = box(buf, s, minfEnd, "minf");
            String type = fourcc(buf, s + 4);
            int payload = s + 8;
            int boxEnd = s + (int) b[0];
            if ("stbl".equals(type)) { stbl = payload; stblEnd = boxEnd; }
            s = boxEnd;
        }
        if (stbl < 0) throw new MovFormatException("video minf missing stbl");
        parseStbl(buf, stbl, stblEnd, mdatPayloadStart, mdatEnd, out);
        if (trackDurationMs > 0 && out.durationMs <= 0) out.durationMs = trackDurationMs;
        return true;
    }

    private static long parseMdhd(ByteBuffer buf, int p, int end) throws MovFormatException {
        if (end - p < 20) throw new MovFormatException("mdhd too short");
        int version = buf.get(p) & 0xFF;
        long timescale, duration;
        if (version == 1) {
            if (end - p < 32) throw new MovFormatException("mdhd v1 too short");
            timescale = buf.getInt(p + 20) & 0xFFFFFFFFL;
            duration = buf.getLong(p + 24);
        } else {
            timescale = buf.getInt(p + 12) & 0xFFFFFFFFL;
            duration = buf.getInt(p + 16) & 0xFFFFFFFFL;
        }
        if (timescale == 0) throw new MovFormatException("mdhd timescale is zero");
        return duration * 1000L / timescale;
    }

    /**
     * Converts the 3x3 tkhd display matrix to the value expected by
     * MediaMuxer.setOrientationHint(). QuickTime portrait MOVs typically carry
     * [0 1 0; -1 0 0], which MediaMuxer preserves when given 90. The mapping was
     * verified against the muxer's output tkhd matrix on DEV-B.
     */
    private static int parseTkhdRotation(ByteBuffer buf, int p, int end) throws MovFormatException {
        if (end - p < 16) throw new MovFormatException("tkhd too short");
        int version = buf.get(p) & 0xFF;
        int matrix = p + (version == 1 ? 52 : 40);
        if (matrix + 36 > end) throw new MovFormatException("tkhd matrix truncated");
        int a = buf.getInt(matrix);
        int b = buf.getInt(matrix + 4);
        int c = buf.getInt(matrix + 12);
        int d = buf.getInt(matrix + 16);
        int one = 65536;
        if (nearFixed(a, one) && nearFixed(d, one) && nearFixed(b, 0) && nearFixed(c, 0)) return 0;
        if (nearFixed(a, 0) && nearFixed(d, 0)
                && nearFixed(b, one) && nearFixed(c, -one)) return 90;
        if (nearFixed(a, -one) && nearFixed(d, -one)
                && nearFixed(b, 0) && nearFixed(c, 0)) return 180;
        if (nearFixed(a, 0) && nearFixed(d, 0)
                && nearFixed(b, -one) && nearFixed(c, one)) return 270;
        // Unsupported/rotated-with-skew or mirrored transform: do not guess a rotation.
        return 0;
    }

    private static boolean nearFixed(int value, int target) {
        long diff = Math.abs((long) value - target);
        return diff <= 2048; // about 3% of 16.16 fixed point 1.0
    }

    private static void parseStbl(ByteBuffer buf, int p, int end, int mdatPayloadStart,
                                  int mdatEnd, MovInfo out) throws MovFormatException {
        int stsd = -1, stsdEnd = -1, stts = -1, sttsEnd = -1, stsc = -1, stscEnd = -1;
        int stsz = -1, stszEnd = -1, stco = -1, stcoEnd = -1, stss = -1, stssEnd = -1;
        int co64 = -1, co64End = -1;
        while (p < end) {
            long[] b = box(buf, p, end, "stbl");
            String type = fourcc(buf, p + 4);
            int payload = p + 8;
            int boxEnd = p + (int) b[0];
            switch (type) {
                case "stsd": stsd = payload; stsdEnd = boxEnd; break;
                case "stts": stts = payload; sttsEnd = boxEnd; break;
                case "stsc": stsc = payload; stscEnd = boxEnd; break;
                case "stsz": stsz = payload; stszEnd = boxEnd; break;
                case "stco": stco = payload; stcoEnd = boxEnd; break;
                case "co64": co64 = payload; co64End = boxEnd; break;
                case "stss": stss = payload; stssEnd = boxEnd; break;
                default: break;
            }
            p = boxEnd;
        }
        if (stsd < 0) throw new MovFormatException("stbl missing stsd");
        if (stts < 0) throw new MovFormatException("stbl missing stts");
        if (stsc < 0) throw new MovFormatException("stbl missing stsc");
        if (stsz < 0) throw new MovFormatException("stbl missing stsz");
        if (stco < 0 && co64 < 0) throw new MovFormatException("stbl missing stco/co64");
        parseStsd(buf, stsd, stsdEnd, out);
        int samples = parseStsz(buf, stsz, stszEnd, out);
        parseStts(buf, stts, sttsEnd, samples, out);
        long[] chunkOffsets = stco >= 0 ? parseChunkOffsets32(buf, stco, stcoEnd)
                : parseChunkOffsets64(buf, co64, co64End);
        int[][] sampleTable = parseStsc(buf, stsc, stscEnd);
        validateChunks(chunkOffsets, sampleTable, samples, mdatPayloadStart, mdatEnd);
        if (stss >= 0) parseStss(buf, stss, stssEnd, samples, out);
        else out.keyframeCount = Math.min(1, samples);  // all samples sync when stss is absent
    }

    private static void parseStsd(ByteBuffer buf, int p, int end, MovInfo out) throws MovFormatException {
        if (end - p < 16) throw new MovFormatException("stsd too short");
        long entries = buf.getInt(p + 4) & 0xFFFFFFFFL;
        if (entries < 1) throw new MovFormatException("stsd has no sample entry");
        int q = p + 8;
        boolean ok = false;
        while (q < end) {
            long[] b = box(buf, q, end, "stsd");
            String format = fourcc(buf, q + 4);
            int boxEnd = q + (int) b[0];
            if ("avc1".equals(format)) {
                if (boxEnd - q < 86) throw new MovFormatException("avc1 entry too short");
                out.sampleEntry = format;
                out.width = buf.getShort(q + 32) & 0xFFFF;
                out.height = buf.getShort(q + 34) & 0xFFFF;
                if (out.width <= 0 || out.height <= 0)
                    throw new MovFormatException("avc1 has invalid dimensions " + out.width + "x" + out.height);
                parseAvcC(buf, q + 86, boxEnd, out);
                ok = true;
                break;
            }
            if ("hvc1".equals(format) || "hev1".equals(format)) {
                if (boxEnd - q < 86) throw new MovFormatException(format + " entry too short");
                out.sampleEntry = format;
                out.width = buf.getShort(q + 32) & 0xFFFF;
                out.height = buf.getShort(q + 34) & 0xFFFF;
                if (out.width <= 0 || out.height <= 0)
                    throw new MovFormatException(format + " has invalid dimensions " + out.width + "x" + out.height);
                parseHvcC(buf, q + 86, boxEnd, out);
                ok = true;
                break;
            }
            q = boxEnd;
        }
        if (!ok) throw new MovFormatException("stsd has no avc1/hvc1 sample entry");
    }

    /** HEVC decoder configuration (hvcC) inside an hvc1/hev1 sample entry. */
    private static void parseHvcC(ByteBuffer buf, int p, int end, MovInfo out) throws MovFormatException {
        int q = p;
        int hvccEnd = -1;
        while (q < end) {
            long[] b = box(buf, q, end, out.sampleEntry);
            String type = fourcc(buf, q + 4);
            int boxEnd = q + (int) b[0];
            if ("hvcC".equals(type)) { hvccEnd = boxEnd; p = q + 8; break; }
            q = boxEnd;
        }
        if (hvccEnd < 0) throw new MovFormatException(out.sampleEntry + " missing hvcC");
        if (hvccEnd - p < 23) throw new MovFormatException("hvcC too short");
        int version = buf.get(p) & 0xFF;
        if (version != 1) throw new MovFormatException("hvcC configurationVersion=" + version);
        out.lengthSize = (buf.get(p + 21) & 0x03) + 1;
        if (out.lengthSize != 4) throw new MovFormatException("hvcC lengthSize=" + out.lengthSize + " (expected 4)");
        int arrays = buf.get(p + 22) & 0xFF;
        if (arrays < 1) throw new MovFormatException("hvcC has no arrays");
    }

    private static void parseAvcC(ByteBuffer buf, int p, int end, MovInfo out) throws MovFormatException {
        int q = p;
        int avccEnd = -1;
        while (q < end) {
            long[] b = box(buf, q, end, "avc1");
            String type = fourcc(buf, q + 4);
            int boxEnd = q + (int) b[0];
            if ("avcC".equals(type)) { avccEnd = boxEnd; p = q + 8; break; }
            q = boxEnd;
        }
        if (avccEnd < 0) throw new MovFormatException("avc1 missing avcC");
        if (avccEnd - p < 7) throw new MovFormatException("avcC too short");
        int version = buf.get(p) & 0xFF;
        if (version != 1) throw new MovFormatException("avcC configurationVersion=" + version);
        out.avcProfile = buf.get(p + 1) & 0xFF;
        out.avcLevel = buf.get(p + 3) & 0xFF;
        out.lengthSize = (buf.get(p + 4) & 0x03) + 1;
        if (out.lengthSize != 4) throw new MovFormatException("avcC lengthSize=" + out.lengthSize + " (expected 4)");
        int spsCount = buf.get(p + 5) & 0x1F;
        if (spsCount < 1) throw new MovFormatException("avcC has no SPS");
        int r = p + 6;
        for (int i = 0; i < spsCount; i++) {
            if (r + 2 > avccEnd) throw new MovFormatException("avcC SPS length truncated");
            int n = buf.getShort(r) & 0xFFFF;
            r += 2;
            if (n < 4 || r + n > avccEnd) throw new MovFormatException("avcC SPS " + i + " invalid length " + n);
            r += n;
        }
        if (r >= avccEnd) throw new MovFormatException("avcC missing PPS count");
        int ppsCount = buf.get(r++) & 0xFF;
        if (ppsCount < 1) throw new MovFormatException("avcC has no PPS");
        for (int i = 0; i < ppsCount; i++) {
            if (r + 2 > avccEnd) throw new MovFormatException("avcC PPS length truncated");
            int n = buf.getShort(r) & 0xFFFF;
            r += 2;
            if (n < 1 || r + n > avccEnd) throw new MovFormatException("avcC PPS " + i + " invalid length " + n);
            r += n;
        }
        out.spsCount = spsCount;
        out.ppsCount = ppsCount;
    }

    private static int parseStsz(ByteBuffer buf, int p, int end, MovInfo out) throws MovFormatException {
        if (end - p < 12) throw new MovFormatException("stsz too short");
        long fixedSize = buf.getInt(p + 4) & 0xFFFFFFFFL;
        long count = buf.getInt(p + 8) & 0xFFFFFFFFL;
        if (count <= 0 || count > 10_000_000L) throw new MovFormatException("stsz invalid sample count " + count);
        long total = 0;
        if (fixedSize == 0) {
            if (end - p < 12 + count * 4) throw new MovFormatException("stsz sample table truncated");
            for (long i = 0; i < count; i++) {
                long s = buf.getInt(p + 12 + (int) i * 4) & 0xFFFFFFFFL;
                if (s == 0) throw new MovFormatException("stsz sample " + (i + 1) + " has zero size");
                total += s;
            }
        } else {
            total = fixedSize * count;
            out.sampleTableEntries = 1;
        }
        if (total <= 0) throw new MovFormatException("stsz total sample bytes is zero");
        out.sampleCount = (int) count;
        return (int) count;
    }

    private static void parseStts(ByteBuffer buf, int p, int end, int samples, MovInfo out)
            throws MovFormatException {
        if (end - p < 8) throw new MovFormatException("stts too short");
        long entries = buf.getInt(p + 4) & 0xFFFFFFFFL;
        if (entries <= 0) throw new MovFormatException("stts has no entries");
        if (end - p < 8 + entries * 8) throw new MovFormatException("stts truncated");
        long counted = 0, duration = 0;
        int prevDelta = -1;
        for (long i = 0; i < entries; i++) {
            long n = buf.getInt(p + 8 + (int) i * 8) & 0xFFFFFFFFL;
            long delta = buf.getInt(p + 12 + (int) i * 8) & 0xFFFFFFFFL;
            if (n == 0 || delta == 0) throw new MovFormatException("stts entry " + i + " has zero count/delta");
            if (prevDelta == -1) prevDelta = (int) delta;
            counted += n;
            duration += n * delta;
        }
        if (counted != samples)
            throw new MovFormatException("stts sample count " + counted + " != stsz " + samples);
        if (duration <= 0) throw new MovFormatException("stts duration is zero");
        out.sampleTableEntries = (int) entries;
    }

    private static long[] parseChunkOffsets32(ByteBuffer buf, int p, int end) throws MovFormatException {
        if (end - p < 8) throw new MovFormatException("stco too short");
        long n = buf.getInt(p + 4) & 0xFFFFFFFFL;
        if (n <= 0 || end - p < 8 + n * 4) throw new MovFormatException("stco truncated/invalid count " + n);
        long[] offsets = new long[(int) n];
        for (int i = 0; i < offsets.length; i++) offsets[i] = buf.getInt(p + 8 + i * 4) & 0xFFFFFFFFL;
        return offsets;
    }

    private static long[] parseChunkOffsets64(ByteBuffer buf, int p, int end) throws MovFormatException {
        if (end - p < 8) throw new MovFormatException("co64 too short");
        long n = buf.getInt(p + 4) & 0xFFFFFFFFL;
        if (n <= 0 || end - p < 8 + n * 8) throw new MovFormatException("co64 truncated/invalid count " + n);
        long[] offsets = new long[(int) n];
        for (int i = 0; i < offsets.length; i++) offsets[i] = buf.getLong(p + 8 + i * 8);
        return offsets;
    }

    private static int[][] parseStsc(ByteBuffer buf, int p, int end) throws MovFormatException {
        if (end - p < 8) throw new MovFormatException("stsc too short");
        long n = buf.getInt(p + 4) & 0xFFFFFFFFL;
        if (n <= 0 || end - p < 8 + n * 12) throw new MovFormatException("stsc truncated/invalid count " + n);
        int[][] table = new int[(int) n][2];
        long prevFirst = 0;
        for (int i = 0; i < n; i++) {
            long first = buf.getInt(p + 8 + i * 12) & 0xFFFFFFFFL;
            long per = buf.getInt(p + 12 + i * 12) & 0xFFFFFFFFL;
            if (first <= prevFirst) throw new MovFormatException("stsc first_chunk not increasing at entry " + i);
            if (per <= 0) throw new MovFormatException("stsc samples_per_chunk=0 at entry " + i);
            prevFirst = first;
            table[i][0] = (int) first;
            table[i][1] = (int) per;
        }
        if (table[0][0] != 1) throw new MovFormatException("stsc first entry is not chunk 1");
        return table;
    }

    private static void validateChunks(long[] offsets, int[][] stsc, int samples, int mdatStart, int mdatEnd)
            throws MovFormatException {
        long sample = 0;
        int entry = 0;
        for (int chunk = 1; chunk <= offsets.length; chunk++) {
            while (entry + 1 < stsc.length && chunk >= stsc[entry + 1][0]) entry++;
            if (chunk < stsc[0][0]) throw new MovFormatException("chunk " + chunk + " before first stsc entry");
            int per = stsc[entry][1];
            long off = offsets[chunk - 1];
            if (off < mdatStart || off > mdatEnd)
                throw new MovFormatException("chunk " + chunk + " offset " + off + " outside mdat");
            sample += per;
        }
        if (sample != samples)
            throw new MovFormatException("stsc chunk mapping yields " + sample + " samples != stsz " + samples);
    }

    private static void parseStss(ByteBuffer buf, int p, int end, int samples, MovInfo out)
            throws MovFormatException {
        if (end - p < 8) throw new MovFormatException("stss too short");
        long n = buf.getInt(p + 4) & 0xFFFFFFFFL;
        if (n <= 0 || end - p < 8 + n * 4) throw new MovFormatException("stss truncated/invalid count " + n);
        int prev = 0;
        for (int i = 0; i < (int) n; i++) {
            int idx = buf.getInt(p + 8 + i * 4);
            if (idx <= prev || idx > samples)
                throw new MovFormatException("stss keyframe index " + idx + " invalid/not increasing");
            prev = idx;
        }
        out.keyframeCount = (int) n;
    }

    private static long[] box(ByteBuffer buf, int pos, int limit, String parent) throws MovFormatException {
        if (limit - pos < 8) throw new MovFormatException("truncated box in " + parent + " at " + pos);
        long size = buf.getInt(pos) & 0xFFFFFFFFL;
        String type = fourcc(buf, pos + 4);
        if (size < 8 || size > limit - pos)
            throw new MovFormatException("bad " + type + " box size " + size + " in " + parent + " at " + pos);
        return new long[]{size};
    }

    private static String fourcc(ByteBuffer buf, int pos) {
        char[] c = new char[4];
        for (int i = 0; i < 4; i++) c[i] = (char) (buf.get(pos + i) & 0xFF);
        return new String(c);
    }

    static String sha256(byte[] data) {
        if (data == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static final class PrefsDedup implements Dedup {
        private final SharedPreferences prefs;
        PrefsDedup(Context context) {
            prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }
        @Override public synchronized boolean seen(String captureId) {
            return prefs.getStringSet(DEDUP_KEY, new HashSet<String>()).contains(captureId);
        }
        @Override public synchronized void record(String captureId, String uri) {
            Set<String> ids = new HashSet<>(prefs.getStringSet(DEDUP_KEY, new HashSet<String>()));
            ids.add(captureId);
            prefs.edit().putStringSet(DEDUP_KEY, ids).apply();
        }
    }

    static final class MediaStoreVideoSink implements Sink {
        private final Context context;

        static final class PendingRow {
            final long dateTakenMillis;
            final String displayName, relativePath;
            PendingRow(long dateTakenMillis, String displayName, String relativePath) {
                this.dateTakenMillis = dateTakenMillis;
                this.displayName = displayName;
                this.relativePath = relativePath;
            }
        }

        private final Map<String, PendingRow> pendingRows = new HashMap<>();

        MediaStoreVideoSink(Context context) { this.context = context; }

        @Override public String insertPending(String displayName, String relativePath, String mimeType,
                                              long dateTakenMillis, long durationMs, int width, int height) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
            values.put(MediaStore.Video.Media.MIME_TYPE, mimeType);
            values.put(MediaStore.Video.Media.DATE_TAKEN, dateTakenMillis);
            long seconds = dateTakenMillis / 1000L;
            values.put(MediaStore.Video.Media.DATE_ADDED, seconds);
            values.put(MediaStore.Video.Media.DATE_MODIFIED, seconds);
            values.put(MediaStore.Video.Media.DURATION, durationMs);
            values.put(MediaStore.Video.Media.WIDTH, width);
            values.put(MediaStore.Video.Media.HEIGHT, height);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.put(MediaStore.Video.Media.RELATIVE_PATH, relativePath);
                values.put(MediaStore.Video.Media.IS_PENDING, 1);
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DCIM), "Camera/F18droid");
                if (!dir.isDirectory() && !dir.mkdirs())
                    throw new IllegalStateException("cannot create " + dir);
                values.put(MediaStore.Video.Media.DATA, new File(dir, displayName).getAbsolutePath());
            }
            Uri uri = context.getContentResolver()
                    .insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return null;
            pendingRows.put(uri.toString(), new PendingRow(dateTakenMillis, displayName, relativePath));
            return uri.toString();
        }

        @Override public void write(String uri, byte[] mov) throws Exception {
            ContentResolver resolver = context.getContentResolver();
            OutputStream out = resolver.openOutputStream(Uri.parse(uri), "w");
            if (out == null) throw new IOException("openOutputStream returned null");
            try (OutputStream stream = out) {
                stream.write(mov);
                stream.flush();
            }
        }

        @Override public void verify(String uri, long expectedBytes, String expectedSha256) throws Exception {
            ContentResolver resolver = context.getContentResolver();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long total = 0;
            try (InputStream in = resolver.openInputStream(Uri.parse(uri))) {
                if (in == null) throw new IOException("openInputStream returned null");
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                    total += n;
                }
            }
            if (total != expectedBytes)
                throw new IOException("video size mismatch wrote=" + total + " expected=" + expectedBytes);
            String actual = hex(md.digest());
            if (!actual.equals(expectedSha256))
                throw new IOException("video sha256 mismatch wrote=" + actual + " expected=" + expectedSha256);
        }

        @Override public void commit(String uri) throws Exception {
            PendingRow pending = pendingRows.remove(uri);
            ContentResolver resolver = context.getContentResolver();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Video.Media.IS_PENDING, 0);
                int updated = resolver.update(Uri.parse(uri), done, null, null);
                if (updated <= 0) throw new IOException("video IS_PENDING commit failed");
            }
            queryCommitted(resolver, uri, pending);
        }

        private void queryCommitted(ContentResolver resolver, String uri, PendingRow pending)
                throws IOException {
            String[] cols = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? new String[]{MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.MIME_TYPE, MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DURATION, MediaStore.Video.Media.WIDTH,
                    MediaStore.Video.Media.HEIGHT, MediaStore.Video.Media.DATE_TAKEN,
                    MediaStore.Video.Media.RELATIVE_PATH, MediaStore.Video.Media.IS_PENDING}
                    : new String[]{MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.MIME_TYPE, MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DURATION, MediaStore.Video.Media.WIDTH,
                    MediaStore.Video.Media.HEIGHT, MediaStore.Video.Media.DATE_TAKEN};
            try (Cursor cur = resolver.query(Uri.parse(uri), cols, null, null, null)) {
                if (cur == null || !cur.moveToFirst())
                    throw new IOException("committed video row not found uri=" + uri);
                long size = cur.getLong(cur.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE));
                if (size <= 0) throw new IOException("committed video row has zero size");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    int pendingCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media.IS_PENDING);
                    if (cur.getInt(pendingCol) != 0)
                        throw new IOException("committed video row still pending");
                }
                Log.i(TAG, "video MediaStore committed uri=" + uri + " size=" + size
                        + " name=" + cur.getString(cur.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME))
                        + " mime=" + cur.getString(cur.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)));
            }
        }

        @Override public void delete(String uri) {
            try {
                context.getContentResolver().delete(Uri.parse(uri), null, null);
            } catch (Exception ignored) { }
            pendingRows.remove(uri);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }
}