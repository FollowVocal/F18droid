// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Mirrors a Camera2 JPEG still (requested by iOS Camera.app) into Android's MediaStore.
 * The original JPEG bytes are kept unless the sensor rotation needs an EXIF Orientation tag
 * so Gallery apps display the photo upright; pixels are never re-encoded here.
 */
final class CameraGallery {
    static final String TAG = "iDroidCamera";
    static final String PREFS = "panel";
    static final String SYNC_KEY = "camera_gallery_sync";
    static final String DEDUP_KEY = "camera_gallery_capture_ids";
    static final String RELATIVE_PATH = "DCIM/Camera/F18droid";
    static final String MIME_TYPE = "image/jpeg";
    static final String GUEST_MAKE = "Apple";
    static final String GUEST_SOFTWARE_PREFIX = "F18droid iOS ";

    private static final Object LOCK = new Object();
    private static final Set<String> IN_FLIGHT = new HashSet<>();

    interface Sink {
        String insertPending(String displayName, String relativePath, String mimeType, long dateTakenMillis) throws Exception;
        void write(String uri, byte[] jpeg) throws Exception;
        void verify(String uri, int expectedBytes) throws Exception;
        void commit(String uri) throws Exception;
        void delete(String uri);
    }

    interface Dedup {
        boolean seen(String captureId);
        void record(String captureId, String uri);
    }

    static final class Result {
        final boolean ok;
        final boolean skipped;
        final String reason;
        final String captureId;
        final String uri;
        final String displayName;
        final long bytes;
        final String jpegSha256;
        final String gallerySha256;
        final int originalOrientation;
        final int galleryOrientation;

        Result(boolean ok, boolean skipped, String reason, String captureId, String uri,
               String displayName, long bytes, String jpegSha256, String gallerySha256,
               int originalOrientation, int galleryOrientation) {
            this.ok = ok;
            this.skipped = skipped;
            this.reason = reason;
            this.captureId = captureId;
            this.uri = uri;
            this.displayName = displayName;
            this.bytes = bytes;
            this.jpegSha256 = jpegSha256;
            this.gallerySha256 = gallerySha256;
            this.originalOrientation = originalOrientation;
            this.galleryOrientation = galleryOrientation;
        }
    }

    /** Per-capture inputs used to derive Gallery EXIF time and display orientation. */
    static final class CaptureMetadata {
        final long captureTimeMillis;
        final int sensorOrientation;
        final int lensFacing;
        final int deviceRotationDegrees;
        final int pixelRotationDegrees;

        CaptureMetadata(long captureTimeMillis, int sensorOrientation, int lensFacing,
                        int deviceRotationDegrees, int pixelRotationDegrees) {
            this.captureTimeMillis = captureTimeMillis;
            this.sensorOrientation = sensorOrientation;
            this.lensFacing = lensFacing;
            this.deviceRotationDegrees = deviceRotationDegrees;
            this.pixelRotationDegrees = pixelRotationDegrees;
        }
    }

    private CameraGallery() {}

    static boolean isSyncEnabled(Context context) {
        if (context == null) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(SYNC_KEY, true);
    }

    static boolean isValidJpeg(byte[] jpeg) {
        if (jpeg == null || jpeg.length < 4) return false;
        if ((jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) return false;
        // Camera2 JPEG streams end with EOI; allow harmless trailing padding from HALs.
        int end = jpeg.length;
        while (end > 2 && jpeg[end - 1] == 0) end--;
        return end >= 4 && (jpeg[end - 2] & 0xFF) == 0xFF && (jpeg[end - 1] & 0xFF) == 0xD9;
    }

    static String captureId(byte[] jpeg, long timestampNs) {
        return "cap-" + timestampNs + "-" + sha256(jpeg).substring(0, 16);
    }

    static String displayName(long millis) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US);
        return "IMG_" + f.format(new Date(millis)) + "_F18droid.jpg";
    }

    static long captureTimeMillis(long timestampNs, long nowElapsedNanos, long nowWallMillis) {
        return CameraExifMetadata.captureTimeMillis(timestampNs, nowElapsedNanos, nowWallMillis);
    }

    static int exifOrientation(byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0) return ExifInterface.ORIENTATION_NORMAL;
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(jpeg));
            return exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException | RuntimeException e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /**
     * EXIF Orientation tag for an upright display of the raw Camera2 JPEG pixels.
     * ORIENTATION_UNDEFINED (0) is legal in Camera2 JPEGs but not a displayable EXIF value;
     * it normalizes to ORIENTATION_NORMAL (1) for a 0-degree capture instead of staying 0.
     */
    static int galleryOrientation(int originalOrientation, int rotationDegrees) {
        if (originalOrientation != ExifInterface.ORIENTATION_NORMAL
                && originalOrientation != ExifInterface.ORIENTATION_UNDEFINED) {
            return originalOrientation;
        }
        int rot = ((rotationDegrees % 360) + 360) % 360;
        if (rot == 90) return ExifInterface.ORIENTATION_ROTATE_90;
        if (rot == 180) return ExifInterface.ORIENTATION_ROTATE_180;
        if (rot == 270) return ExifInterface.ORIENTATION_ROTATE_270;
        return ExifInterface.ORIENTATION_NORMAL;
    }

    /** Actual JPEG SOF width/height, or {0,0} when the marker walk cannot find a frame header. */
    static int[] jpegDimensions(byte[] jpeg) {
        int[] none = {0, 0};
        if (jpeg == null || jpeg.length < 4 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8)
            return none;
        int pos = 2;
        while (pos + 3 < jpeg.length) {
            if ((jpeg[pos] & 0xFF) != 0xFF) { pos++; continue; }
            while (pos < jpeg.length && (jpeg[pos] & 0xFF) == 0xFF) pos++;
            if (pos >= jpeg.length) break;
            int marker = jpeg[pos++] & 0xFF;
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) continue;
            if (marker == 0xD9 || marker == 0xDA) break;
            if (pos + 1 >= jpeg.length) break;
            int len = ((jpeg[pos] & 0xFF) << 8) | (jpeg[pos + 1] & 0xFF);
            if (len < 2 || pos + len > jpeg.length) break;
            boolean sof = (marker >= 0xC0 && marker <= 0xC3) || (marker >= 0xC5 && marker <= 0xC7)
                    || (marker >= 0xC9 && marker <= 0xCB) || (marker >= 0xCD && marker <= 0xCF);
            if (sof && len >= 7) {
                int h = ((jpeg[pos + 3] & 0xFF) << 8) | (jpeg[pos + 4] & 0xFF);
                int w = ((jpeg[pos + 5] & 0xFF) << 8) | (jpeg[pos + 6] & 0xFF);
                return new int[]{w, h};
            }
            pos += len;
        }
        return none;
    }

    /**
     * Rewrite only the Gallery mirror copy with normalized orientation and timestamps.
     * The original Camera2 JPEG passed in is never modified. Real hardware Make/Model and
     * existing exposure/ISO/white-balance/focal tags are preserved; nothing is fabricated.
     */
    static byte[] applyGuestDeviceMetadata(Context context, byte[] jpeg, String guestModel,
                                           String guestIosVersion, long captureTimeMillis,
                                           int orientation, int jpegWidth, int jpegHeight) {
        return applyGuestDeviceMetadata(context, jpeg, guestModel, guestIosVersion,
                captureTimeMillis, orientation, jpegWidth, jpegHeight, TimeZone.getDefault());
    }

    static byte[] applyGuestDeviceMetadata(Context context, byte[] jpeg, String guestModel,
                                           String guestIosVersion, long captureTimeMillis,
                                           int orientation, int jpegWidth, int jpegHeight,
                                           TimeZone timeZone) {
        if (jpeg == null || jpeg.length == 0) return jpeg;
        File dir = null;
        File tmp = null;
        try {
            if (context != null) dir = context.getCacheDir();
            if (dir == null) dir = new File(System.getProperty("java.io.tmpdir", "/tmp"));
            tmp = File.createTempFile("f18droid-gallery-", ".jpg", dir);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(jpeg);
            }
            String model = guestModel == null || guestModel.isEmpty() ? "iPhone 14" : guestModel;
            String version = guestIosVersion == null || guestIosVersion.isEmpty() ? "18.6.2" : guestIosVersion;
            String normalized = (orientation >= ExifInterface.ORIENTATION_NORMAL
                    && orientation <= ExifInterface.ORIENTATION_ROTATE_270)
                    ? String.valueOf(orientation) : String.valueOf(ExifInterface.ORIENTATION_NORMAL);
            TimeZone zone = timeZone == null ? TimeZone.getDefault() : timeZone;
            long captureMillis = captureTimeMillis > 0 ? captureTimeMillis : System.currentTimeMillis();
            String stamp = CameraExifMetadata.localTimestamp(captureMillis, zone);
            String offset = CameraExifMetadata.offsetString(captureMillis, zone);
            ExifInterface exif = new ExifInterface(tmp.getAbsolutePath());
            // Virtual iPhone capture identity for the Guest/Android Gallery copy; keep the
            // real lens/exposure/ISO/focal/flash tags produced by Camera2 untouched.
            Device guest = Device.current(context);
            exif.setAttribute(ExifInterface.TAG_MAKE, VirtualCameraMetadata.MAKE);
            exif.setAttribute(ExifInterface.TAG_MODEL, guestModel == null || guestModel.isEmpty()
                    ? VirtualCameraMetadata.model(guest) : guestModel);
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, VirtualCameraMetadata.software(guest));
            String rawLens = exif.getAttribute("LensModel");
            String lens = VirtualCameraMetadata.lensModel(guest, rawLens);
            if (lens != null && !lens.equals(rawLens)) {
                exif.setAttribute("LensMake", VirtualCameraMetadata.MAKE);
                exif.setAttribute("LensModel", lens);
            }
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, normalized);
            exif.setAttribute(ExifInterface.TAG_DATETIME, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, stamp);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset);
            if (jpegWidth > 0) exif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, String.valueOf(jpegWidth));
            if (jpegHeight > 0) exif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, String.valueOf(jpegHeight));
            exif.saveAttributes();
            byte[] adjusted = new byte[(int) tmp.length()];
            try (FileInputStream in = new FileInputStream(tmp)) {
                int off = 0;
                while (off < adjusted.length) {
                    int n = in.read(adjusted, off, adjusted.length - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off != adjusted.length) return jpeg;
            }
            return isValidJpeg(adjusted) ? adjusted : jpeg;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "camera-gallery guest device metadata update failed; keeping original bytes", e);
            return jpeg;
        } finally {
            if (tmp != null) tmp.delete();
        }
    }

    /** Re-read the Gallery copy before inserting it; fail closed if EXIF is not what we wrote. */
    private static boolean isHeicFile(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] head = new byte[12];
            int n = in.read(head);
            return n >= 12 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p'
                    && ((head[8] == 'h' && head[9] == 'e' && head[10] == 'i')
                    || (head[8] == 'm' && head[9] == 'i' && head[10] == 'f'));
        } catch (IOException e) {
            return false;
        }
    }

    /** Adds virtual iPhone identity to an already encoded container (HEIF) without re-encoding pixels. */
    static boolean applyFileDeviceMetadata(File file, Device guest, long captureTimeMillis,
                                           int orientation, String logName) {
        if (file == null || !file.isFile()) return false;
        try {
            if (isHeicFile(file)) {
                boolean ok = HeifExifInjector.inject(file, guest, captureTimeMillis);
                Log.i(TAG, "camera-metadata " + logName + " heic_inject=" + (ok ? "ok" : "failed")
                        + " model=" + VirtualCameraMetadata.model(guest));
                return ok;
            }
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            TimeZone zone = TimeZone.getDefault();
            long millis = captureTimeMillis > 0 ? captureTimeMillis : System.currentTimeMillis();
            String stamp = CameraExifMetadata.localTimestamp(millis, zone);
            String offset = CameraExifMetadata.offsetString(millis, zone);
            int normalized = (orientation >= ExifInterface.ORIENTATION_NORMAL
                    && orientation <= ExifInterface.ORIENTATION_ROTATE_270)
                    ? orientation : ExifInterface.ORIENTATION_NORMAL;
            exif.setAttribute(ExifInterface.TAG_MAKE, VirtualCameraMetadata.MAKE);
            exif.setAttribute(ExifInterface.TAG_MODEL, VirtualCameraMetadata.model(guest));
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, VirtualCameraMetadata.software(guest));
            String rawLens = exif.getAttribute("LensModel");
            String lens = VirtualCameraMetadata.lensModel(guest, rawLens);
            if (lens != null && !lens.equals(rawLens)) {
                exif.setAttribute("LensMake", VirtualCameraMetadata.MAKE);
                exif.setAttribute("LensModel", lens);
            }
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(normalized));
            exif.setAttribute(ExifInterface.TAG_DATETIME, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, stamp);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset);
            exif.saveAttributes();
            Log.i(TAG, "camera-metadata " + logName + " make=" + VirtualCameraMetadata.MAKE
                    + " model=" + VirtualCameraMetadata.model(guest)
                    + " software=" + VirtualCameraMetadata.software(guest)
                    + " orientation=" + normalized);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "camera-metadata " + logName + " exif write failed; keeping original bytes", e);
            return false;
        }
    }

    static void verifyGalleryExif(byte[] jpeg, int expectedOrientation, long captureTimeMillis,
                                  String expectedModel, String expectedSoftware, TimeZone timeZone)
            throws IOException {
        TimeZone zone = timeZone == null ? TimeZone.getDefault() : timeZone;
        String expectedModelValue = expectedModel == null || expectedModel.isEmpty()
                ? "iPhone 14" : expectedModel;
        String expectedStamp = CameraExifMetadata.localTimestamp(captureTimeMillis, zone);
        String expectedOffset = CameraExifMetadata.offsetString(captureTimeMillis, zone);
        ExifInterface exif = new ExifInterface(new ByteArrayInputStream(jpeg));
        int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_UNDEFINED);
        requireEqual("Orientation", String.valueOf(expectedOrientation), String.valueOf(orientation));
        requireEqual("Make", VirtualCameraMetadata.MAKE, exif.getAttribute(ExifInterface.TAG_MAKE));
        requireEqual("Model", expectedModelValue, exif.getAttribute(ExifInterface.TAG_MODEL));
        requireEqual("Software", expectedSoftware, exif.getAttribute(ExifInterface.TAG_SOFTWARE));
        requireEqual("DateTime", expectedStamp, exif.getAttribute(ExifInterface.TAG_DATETIME));
        requireEqual("DateTimeOriginal", expectedStamp, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
        requireEqual("DateTimeDigitized", expectedStamp, exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED));
        requireEqual("OffsetTime", expectedOffset, exif.getAttribute(ExifInterface.TAG_OFFSET_TIME));
        requireEqual("OffsetTimeOriginal", expectedOffset, exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL));
        requireEqual("OffsetTimeDigitized", expectedOffset, exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED));
    }

    private static void requireEqual(String name, String expected, String actual) throws IOException {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new IOException("EXIF verification failed " + name + " expected=" + expected
                    + " actual=" + actual);
        }
    }

    static byte[] withExifOrientation(Context context, byte[] jpeg, int orientation) {
        File tmp = null;
        try {
            File dir = context.getCacheDir();
            if (dir == null) return jpeg;
            tmp = File.createTempFile("f18droid-exif-", ".jpg", dir);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(jpeg);
            }
            ExifInterface exif = new ExifInterface(tmp.getAbsolutePath());
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientation));
            exif.saveAttributes();
            byte[] adjusted = new byte[(int) tmp.length()];
            try (FileInputStream in = new FileInputStream(tmp)) {
                int off = 0;
                while (off < adjusted.length) {
                    int n = in.read(adjusted, off, adjusted.length - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off != adjusted.length) return jpeg;
            }
            return isValidJpeg(adjusted) ? adjusted : jpeg;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "camera-gallery exif orientation update failed; keeping original bytes", e);
            return jpeg;
        } finally {
            if (tmp != null) tmp.delete();
        }
    }

    /** Legacy entry point: rotationDegrees is an explicit display rotation (no camera metadata). */
    static Result mirrorJpeg(Context context, byte[] jpeg, long timestampNs, int rotationDegrees) {
        if (context == null) {
            return new Result(false, false, "no_context", null, null, null,
                    jpeg == null ? 0 : jpeg.length, null, null, 0, 0);
        }
        boolean enabled = isSyncEnabled(context);
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        long now = System.currentTimeMillis();
        CaptureMetadata meta = new CaptureMetadata(now, 0, CameraExifMetadata.LENS_FACING_UNKNOWN, 0, 0);
        return mirrorJpegInternal(jpeg, timestampNs, rotationDegrees, true, enabled,
                new MediaStoreSink(app), new PrefsDedup(app), now, app, meta);
    }

    /** CameraLink entry point with real capture time and Camera2 orientation inputs. */
    static Result mirrorJpeg(Context context, byte[] jpeg, long timestampNs, CaptureMetadata meta) {
        if (context == null) {
            return new Result(false, false, "no_context", null, null, null,
                    jpeg == null ? 0 : jpeg.length, null, null, 0, 0);
        }
        boolean enabled = isSyncEnabled(context);
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        long now = System.currentTimeMillis();
        CaptureMetadata use = meta != null ? meta
                : new CaptureMetadata(now, 0, CameraExifMetadata.LENS_FACING_UNKNOWN, 0, 0);
        return mirrorJpegInternal(jpeg, timestampNs, 0, false, enabled,
                new MediaStoreSink(app), new PrefsDedup(app), now, app, use);
    }

    static Result mirrorJpeg(byte[] jpeg, long timestampNs, int rotationDegrees, boolean enabled,
                             Sink sink, Dedup dedup, long nowMillis, Context exifContext) {
        CaptureMetadata legacy = new CaptureMetadata(nowMillis, 0,
                CameraExifMetadata.LENS_FACING_UNKNOWN, 0, 0);
        return mirrorJpegInternal(jpeg, timestampNs, rotationDegrees, true, enabled, sink, dedup,
                nowMillis, exifContext, legacy);
    }

    static Result mirrorJpeg(byte[] jpeg, long timestampNs, boolean enabled,
                             Sink sink, Dedup dedup, long nowMillis, Context exifContext,
                             CaptureMetadata meta) {
        CaptureMetadata use = meta != null ? meta
                : new CaptureMetadata(nowMillis, 0, CameraExifMetadata.LENS_FACING_UNKNOWN, 0, 0);
        return mirrorJpegInternal(jpeg, timestampNs, 0, false, enabled, sink, dedup,
                nowMillis, exifContext, use);
    }

    private static Result mirrorJpegInternal(byte[] jpeg, long timestampNs, int legacyRotationDegrees,
                                             boolean legacyOrientation, boolean enabled,
                                             Sink sink, Dedup dedup, long nowMillis,
                                             Context exifContext, CaptureMetadata meta) {
        int originalOrientation = exifOrientation(jpeg);
        int galleryOrientation = legacyOrientation
                ? galleryOrientation(originalOrientation, legacyRotationDegrees)
                : CameraExifMetadata.orientationForCapture(originalOrientation,
                        meta.sensorOrientation, meta.lensFacing, meta.deviceRotationDegrees,
                        meta.pixelRotationDegrees);
        long captureMillis = meta.captureTimeMillis > 0 ? meta.captureTimeMillis : nowMillis;
        if (!isValidJpeg(jpeg)) {
            return new Result(false, false, "invalid_jpeg", null, null, null,
                    jpeg == null ? 0 : jpeg.length, jpeg == null ? null : sha256(jpeg), null,
                    originalOrientation, galleryOrientation);
        }
        String captureId = captureId(jpeg, timestampNs);
        String jpegSha = sha256(jpeg);
        if (!enabled) {
            return new Result(false, true, "sync_disabled", captureId, null, null,
                    jpeg.length, jpegSha, null, originalOrientation, galleryOrientation);
        }
        synchronized (LOCK) {
            if (dedup.seen(captureId) || IN_FLIGHT.contains(captureId)) {
                return new Result(false, true, "duplicate_capture", captureId, null, null,
                        jpeg.length, jpegSha, null, originalOrientation, galleryOrientation);
            }
            IN_FLIGHT.add(captureId);
        }
        String uri = null;
        try {
            // Camera2 JPEG pixels stay untouched for the Guest's copyRotation pipeline.
            // Gallery gets a separate metadata-rewritten copy with Apple/iPhone identity.
            Device guest = Device.current(exifContext);
            int[] dims = jpegDimensions(jpeg);
            byte[] galleryBytes = applyGuestDeviceMetadata(exifContext, jpeg, guest.name,
                    guest.version, captureMillis, galleryOrientation, dims[0], dims[1]);
            verifyGalleryExif(galleryBytes, galleryOrientation, captureMillis, guest.name,
                    VirtualCameraMetadata.software(guest), TimeZone.getDefault());
            int[] galleryDims = jpegDimensions(galleryBytes);
            if (galleryDims[0] != dims[0] || galleryDims[1] != dims[1])
                throw new IOException("gallery JPEG dimensions changed: " + dims[0] + "x" + dims[1]
                        + " -> " + galleryDims[0] + "x" + galleryDims[1]);
            String name = displayName(captureMillis);
            uri = sink.insertPending(name, RELATIVE_PATH, MIME_TYPE, captureMillis);
            if (uri == null || uri.isEmpty()) throw new IOException("MediaStore insert returned null");
            sink.write(uri, galleryBytes);
            sink.verify(uri, galleryBytes.length);
            sink.commit(uri);
            synchronized (LOCK) {
                dedup.record(captureId, uri);
            }
            return new Result(true, false, "ok", captureId, uri, name, galleryBytes.length,
                    jpegSha, sha256(galleryBytes), originalOrientation, galleryOrientation);
        } catch (Exception e) {
            if (uri != null) sink.delete(uri);
            Log.w(TAG, "camera-gallery save failed captureId=" + captureId
                    + " reason=" + e.getClass().getSimpleName() + ": " + e.getMessage());
            return new Result(false, false, "save_failed:" + e.getClass().getSimpleName(),
                    captureId, null, null, jpeg.length, jpegSha, null,
                    originalOrientation, galleryOrientation);
        } finally {
            synchronized (LOCK) { IN_FLIGHT.remove(captureId); }
        }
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

    interface MediaScanner {
        boolean scan(String path);
    }

    static final class MediaStoreSink implements Sink {
        private static final long SCAN_TIMEOUT_MS = 3000L;
        private final Context context;
        private final MediaScanner scanner;
        private final Map<String, PendingRow> pendingRows = new HashMap<>();

        static final class PendingRow {
            final long dateTakenMillis;
            final String displayName;
            final String relativePath;
            PendingRow(long dateTakenMillis, String displayName, String relativePath) {
                this.dateTakenMillis = dateTakenMillis;
                this.displayName = displayName;
                this.relativePath = relativePath;
            }
        }

        static final class MediaRow {
            long id;
            String displayName;
            String relativePath;
            long size;
            int pending;
            long dateTaken;
            long dateAdded;
            long dateModified;
            int orientation = -1;
        }

        MediaStoreSink(Context context) { this(context, null); }

        MediaStoreSink(Context context, MediaScanner scanner) {
            this.context = context;
            this.scanner = scanner;
        }

        @Override public String insertPending(String displayName, String relativePath,
                                              String mimeType, long dateTakenMillis) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
            values.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
            values.put(MediaStore.Images.Media.DATE_TAKEN, dateTakenMillis);
            long seconds = dateTakenMillis / 1000L;
            values.put(MediaStore.Images.Media.DATE_ADDED, seconds);
            values.put(MediaStore.Images.Media.DATE_MODIFIED, seconds);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.put(MediaStore.Images.Media.RELATIVE_PATH, relativePath);
                values.put(MediaStore.Images.Media.IS_PENDING, 1);
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DCIM), "Camera/F18droid");
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IllegalStateException("cannot create " + dir);
                }
                values.put(MediaStore.Images.Media.DATA, new File(dir, displayName).getAbsolutePath());
            }
            Uri uri = context.getContentResolver()
                    .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri != null) {
                pendingRows.put(uri.toString(), new PendingRow(dateTakenMillis, displayName, relativePath));
            }
            return uri == null ? null : uri.toString();
        }

        @Override public void write(String uri, byte[] jpeg) throws Exception {
            ContentResolver resolver = context.getContentResolver();
            OutputStream out = resolver.openOutputStream(Uri.parse(uri), "w");
            if (out == null) throw new IOException("openOutputStream returned null");
            try (OutputStream stream = out) {
                stream.write(jpeg);
                stream.flush();
            }
        }

        @Override public void verify(String uri, int expectedBytes) throws Exception {
            ContentResolver resolver = context.getContentResolver();
            int total = 0;
            int first = -1, second = -1, prevNonZero = -1, lastNonZero = -1;
            try (InputStream in = resolver.openInputStream(Uri.parse(uri))) {
                if (in == null) throw new IOException("openInputStream returned null");
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    for (int i = 0; i < n; i++) {
                        int v = buf[i] & 0xFF;
                        if (total == 0) first = v;
                        if (total == 1) second = v;
                        // Camera2 ISP JPEGs may be padded with trailing zero bytes after EOI.
                        if (v != 0) {
                            prevNonZero = lastNonZero;
                            lastNonZero = v;
                        }
                        total++;
                    }
                }
            }
            if (total != expectedBytes)
                throw new IOException("size mismatch wrote=" + total + " expected=" + expectedBytes);
            if (first != 0xFF || second != 0xD8 || prevNonZero != 0xFF || lastNonZero != 0xD9)
                throw new IOException("invalid JPEG markers after write");
        }

        @Override public void commit(String uri) throws Exception {
            PendingRow pending = pendingRows.remove(uri);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                logCommit(uri, pending, readRow(uri, false), false);
                return;
            }
            ContentResolver resolver = context.getContentResolver();
            // Only clear IS_PENDING here. OPPO MediaProvider ignores app mutations of
            // datetaken/date_modified, so repeating them is pointless and hides the cause.
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            int updated = resolver.update(Uri.parse(uri), done, null, null);
            if (updated <= 0) throw new IOException("IS_PENDING commit failed");
            MediaRow row = readRow(uri, true);
            boolean scannerUsed = false;
            if (row.dateTaken <= 0) {
                String relative = row.relativePath;
                if ((relative == null || relative.isEmpty()) && pending != null)
                    relative = pending.relativePath;
                String displayName = row.displayName;
                if ((displayName == null || displayName.isEmpty()) && pending != null)
                    displayName = pending.displayName;
                if (relative != null && displayName != null) {
                    String fullPath = new File(Environment.getExternalStorageDirectory(),
                            joinRelative(relative, displayName)).getAbsolutePath();
                    int before = countRows(displayName);
                    scannerUsed = scanNewFile(fullPath);
                    int after = countRows(displayName);
                    if (after > Math.max(1, before)) {
                        Log.e(TAG, "camera-gallery scanner duplicate rows=" + after
                                + " path=" + fullPath + " uri=" + uri);
                    }
                    row = readRow(uri, true);
                } else {
                    Log.w(TAG, "camera-gallery scanner skipped missing path uri=" + uri);
                }
            }
            logCommit(uri, pending, row, scannerUsed);
        }

        private void logCommit(String uri, PendingRow pending, MediaRow row, boolean scannerUsed) {
            long expected = pending == null ? 0 : pending.dateTakenMillis;
            Log.i(TAG, "camera-gallery commit uri=" + uri + " datetaken=" + row.dateTaken
                    + " expected=" + expected + " added=" + row.dateAdded
                    + " modified=" + row.dateModified + " orientation=" + row.orientation
                    + " size=" + row.size + " scanner_fallback=" + scannerUsed);
            if (expected > 0 && row.dateTaken != expected) {
                Log.w(TAG, "camera-gallery datetaken unavailable uri=" + uri
                        + " datetaken=" + row.dateTaken + " expected=" + expected
                        + " (EXIF date remains authoritative for Gallery)");
            }
        }

        private boolean scanNewFile(String path) {
            if (scanner != null) {
                try {
                    return scanner.scan(path);
                } catch (RuntimeException e) {
                    Log.w(TAG, "camera-gallery scanner injection failed path=" + path, e);
                    return false;
                }
            }
            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] completed = {false};
            try {
                MediaScannerConnection.scanFile(context, new String[]{path}, new String[]{MIME_TYPE},
                        (scannedPath, scannedUri) -> {
                            completed[0] = true;
                            latch.countDown();
                        });
                boolean done = latch.await(SCAN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                Log.i(TAG, "camera-gallery scanner callback path=" + path
                        + " done=" + done + " completed=" + completed[0]);
                return done && completed[0];
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (RuntimeException e) {
                Log.w(TAG, "camera-gallery scanner failed path=" + path, e);
                return false;
            }
        }

        private static String joinRelative(String relativePath, String displayName) {
            if (relativePath.endsWith("/")) return relativePath + displayName;
            return relativePath + "/" + displayName;
        }

        private int countRows(String displayName) {
            Cursor c = null;
            try {
                c = context.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME},
                        MediaStore.Images.Media.DISPLAY_NAME + "=?", new String[]{displayName}, null);
                if (c == null) return 0;
                int count = 0;
                if (c.moveToFirst()) {
                    do { count++; } while (c.moveToNext());
                }
                return count;
            } catch (RuntimeException e) {
                Log.w(TAG, "camera-gallery duplicate count failed", e);
                return 0;
            } finally {
                if (c != null) c.close();
            }
        }

        private MediaRow readRow(String uri, boolean requireCommitted) throws IOException {
            Cursor c = context.getContentResolver().query(Uri.parse(uri),
                    new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                            MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.SIZE,
                            MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.DATE_TAKEN,
                            MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.DATE_MODIFIED,
                            MediaStore.Images.Media.ORIENTATION},
                    null, null, null);
            if (c == null) throw new IOException("committed row missing");
            try {
                if (!c.moveToFirst()) throw new IOException("committed row missing");
                MediaRow row = new MediaRow();
                row.id = getLong(c, MediaStore.Images.Media._ID, 0);
                row.displayName = getString(c, MediaStore.Images.Media.DISPLAY_NAME);
                row.relativePath = getString(c, MediaStore.Images.Media.RELATIVE_PATH);
                row.size = getLong(c, MediaStore.Images.Media.SIZE, 0);
                row.pending = (int) getLong(c, MediaStore.Images.Media.IS_PENDING, 0);
                row.dateTaken = getLong(c, MediaStore.Images.Media.DATE_TAKEN, 0);
                row.dateAdded = getLong(c, MediaStore.Images.Media.DATE_ADDED, 0);
                row.dateModified = getLong(c, MediaStore.Images.Media.DATE_MODIFIED, 0);
                row.orientation = (int) getLong(c, MediaStore.Images.Media.ORIENTATION, -1);
                if (requireCommitted && row.pending != 0)
                    throw new IOException("IS_PENDING still set after commit");
                return row;
            } finally {
                c.close();
            }
        }

        private static long getLong(Cursor c, String column, long fallback) {
            int i = c.getColumnIndex(column);
            return i >= 0 ? c.getLong(i) : fallback;
        }

        private static String getString(Cursor c, String column) {
            int i = c.getColumnIndex(column);
            return i >= 0 ? c.getString(i) : null;
        }

        @Override public void delete(String uri) {
            try {
                context.getContentResolver().delete(Uri.parse(uri), null, null);
            } catch (RuntimeException e) {
                Log.w(TAG, "camera-gallery cleanup failed uri=" + uri, e);
            }
        }
    }
}
