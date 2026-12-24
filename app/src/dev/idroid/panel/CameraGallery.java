// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.ExifInterface;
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
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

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

    static int exifOrientation(byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0) return ExifInterface.ORIENTATION_NORMAL;
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(jpeg));
            return exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException | RuntimeException e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /** EXIF Orientation tag for an upright display of the raw Camera2 JPEG pixels. */
    static int galleryOrientation(int originalOrientation, int rotationDegrees) {
        if (originalOrientation != ExifInterface.ORIENTATION_NORMAL
                && originalOrientation != ExifInterface.ORIENTATION_UNDEFINED) {
            return originalOrientation;
        }
        int rot = ((rotationDegrees % 360) + 360) % 360;
        if (rot == 90) return ExifInterface.ORIENTATION_ROTATE_90;
        if (rot == 180) return ExifInterface.ORIENTATION_ROTATE_180;
        if (rot == 270) return ExifInterface.ORIENTATION_ROTATE_270;
        return originalOrientation;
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

    static Result mirrorJpeg(Context context, byte[] jpeg, long timestampNs, int rotationDegrees) {
        if (context == null) {
            return new Result(false, false, "no_context", null, null, null,
                    jpeg == null ? 0 : jpeg.length, null, null, 0, 0);
        }
        boolean enabled = isSyncEnabled(context);
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        return mirrorJpeg(jpeg, timestampNs, rotationDegrees, enabled,
                new MediaStoreSink(app), new PrefsDedup(app), System.currentTimeMillis(), app);
    }

    static Result mirrorJpeg(byte[] jpeg, long timestampNs, int rotationDegrees, boolean enabled,
                             Sink sink, Dedup dedup, long nowMillis, Context exifContext) {
        int originalOrientation = exifOrientation(jpeg);
        int galleryOrientation = galleryOrientation(originalOrientation, rotationDegrees);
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
            byte[] galleryBytes = jpeg;
            if (galleryOrientation != originalOrientation) {
                // Camera2 JPEG pixels stay unrotated (JPEG_ORIENTATION=0) for the Guest's
                // copyRotation pipeline. Gallery reads EXIF, so tag the copy with that rotation
                // while leaving all other EXIF and the compressed pixels untouched.
                galleryBytes = exifContext != null
                        ? withExifOrientation(exifContext, jpeg, galleryOrientation)
                        : jpeg;
            }
            String name = displayName(nowMillis);
            uri = sink.insertPending(name, RELATIVE_PATH, MIME_TYPE, nowMillis);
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

    private static final class MediaStoreSink implements Sink {
        private final Context context;
        MediaStoreSink(Context context) { this.context = context; }

        @Override public String insertPending(String displayName, String relativePath,
                                              String mimeType, long dateTakenMillis) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
            values.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
            values.put(MediaStore.Images.Media.DATE_TAKEN, dateTakenMillis);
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
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            int updated = context.getContentResolver().update(Uri.parse(uri), done, null, null);
            if (updated <= 0) throw new IOException("IS_PENDING commit failed");
            Cursor c = context.getContentResolver().query(Uri.parse(uri),
                    new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                            MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.SIZE,
                            MediaStore.Images.Media.IS_PENDING}, null, null, null);
            if (c != null) {
                try {
                    if (!c.moveToFirst()) throw new IOException("committed row missing");
                    int pending = c.getColumnIndex(MediaStore.Images.Media.IS_PENDING);
                    if (pending >= 0 && c.getInt(pending) != 0)
                        throw new IOException("IS_PENDING still set after commit");
                } finally { c.close(); }
            }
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
