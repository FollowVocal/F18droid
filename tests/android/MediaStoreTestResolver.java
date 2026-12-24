// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.media.ExifInterface;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * HOST MOCK of the OPPO MediaProvider behaviors observed in R117-CAMERA-10.11 logs:
 * insert/commit does not derive DATE_TAKEN from the written JPEG, app updates to
 * datetaken/date_modified are ignored, and the deprecated orientation column reads 0.
 * A simulated public MediaScannerConnection scan can derive DATE_TAKEN from EXIF.
 */
final class MediaStoreTestResolver extends ContentResolver {
    static final class Row {
        String uri;
        long id;
        String name;
        String relativePath;
        String mime;
        String path;
        long dateTaken = -1;
        long size;
        long dateAdded;
        long dateModified;
        int pending;
        int orientation;
        byte[] bytes;
    }

    static final class UpdateCall {
        final String uri;
        final Map<String, Object> values;
        UpdateCall(String uri, ContentValues values) {
            this.uri = uri;
            this.values = new HashMap<>(values.values);
        }
    }

    final Map<String, Row> rows = new LinkedHashMap<>();
    final List<Map<String, Object>> inserts = new ArrayList<>();
    final List<UpdateCall> updates = new ArrayList<>();
    final List<String> scanPaths = new ArrayList<>();
    final List<String> deleted = new ArrayList<>();
    boolean ignoreDateMutations = true;
    boolean ignoreInsertDateTaken = true;
    boolean scanPopulatesDate = true;
    boolean scanFails = false;
    boolean scanCreatesDuplicate = false;
    boolean failUpdate = false;
    int providerOrientation = 0;
    private int nextId = 1;

    private static String normalize(String relativePath) {
        if (relativePath == null) return "";
        return relativePath.endsWith("/") ? relativePath : relativePath + "/";
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        String u = "content://media/external/images/media/" + nextId;
        Row r = new Row();
        r.uri = u;
        r.id = nextId++;
        r.name = String.valueOf(values.get(MediaStore.Images.Media.DISPLAY_NAME));
        r.mime = String.valueOf(values.get(MediaStore.Images.Media.MIME_TYPE));
        r.relativePath = values.get(MediaStore.Images.Media.RELATIVE_PATH) == null
                ? "" : String.valueOf(values.get(MediaStore.Images.Media.RELATIVE_PATH));
        r.path = "/storage/emulated/0/" + normalize(r.relativePath) + r.name;
        Object pending = values.get(MediaStore.Images.Media.IS_PENDING);
        r.pending = pending instanceof Number ? ((Number) pending).intValue() : 0;
        Object added = values.get(MediaStore.Images.Media.DATE_ADDED);
        if (added instanceof Number) r.dateAdded = ((Number) added).longValue();
        Object modified = values.get(MediaStore.Images.Media.DATE_MODIFIED);
        if (modified instanceof Number) r.dateModified = ((Number) modified).longValue();
        Object taken = values.get(MediaStore.Images.Media.DATE_TAKEN);
        if (!ignoreInsertDateTaken && taken instanceof Number) r.dateTaken = ((Number) taken).longValue();
        r.orientation = providerOrientation;
        rows.put(u, r);
        inserts.add(new HashMap<>(values.values));
        return Uri.parse(u);
    }

    @Override public OutputStream openOutputStream(Uri uri, String mode) {
        final Row row = rows.get(uri.toString());
        if (row == null) return null;
        return new ByteArrayOutputStream() {
            @Override public void close() throws IOException {
                row.bytes = toByteArray();
                row.size = row.bytes.length;
            }
        };
    }

    @Override public InputStream openInputStream(Uri uri) {
        Row row = rows.get(uri.toString());
        if (row == null || row.bytes == null) return null;
        return new ByteArrayInputStream(row.bytes);
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        updates.add(new UpdateCall(uri.toString(), values));
        if (failUpdate) return 0;
        Row row = rows.get(uri.toString());
        if (row == null) return 0;
        for (Map.Entry<String, Object> e : values.values.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (ignoreDateMutations && (MediaStore.Images.Media.DATE_TAKEN.equals(k)
                    || MediaStore.Images.Media.DATE_MODIFIED.equals(k))) {
                continue;
            }
            if (MediaStore.Images.Media.IS_PENDING.equals(k) && v instanceof Number) {
                row.pending = ((Number) v).intValue();
                row.orientation = providerOrientation;
            } else if (MediaStore.Images.Media.DATE_TAKEN.equals(k) && v instanceof Number) {
                row.dateTaken = ((Number) v).longValue();
            } else if (MediaStore.Images.Media.DATE_MODIFIED.equals(k) && v instanceof Number) {
                row.dateModified = ((Number) v).longValue();
            } else if (MediaStore.Images.Media.DATE_ADDED.equals(k) && v instanceof Number) {
                row.dateAdded = ((Number) v).longValue();
            }
        }
        return 1;
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        deleted.add(uri.toString());
        return rows.remove(uri.toString()) == null ? 0 : 1;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] args, String sort) {
        List<Row> result = new ArrayList<>();
        if (MediaStore.Images.Media.EXTERNAL_CONTENT_URI.equals(uri)) {
            String wanted = args != null && args.length > 0 ? args[0] : null;
            for (Row r : rows.values()) {
                if (wanted == null || wanted.equals(r.name)) result.add(r);
            }
        } else {
            Row r = rows.get(uri.toString());
            if (r == null) return null;
            result.add(r);
        }
        return cursor(projection, result);
    }

    /** Called by a test-injected MediaStoreSink.MediaScanner to emulate MediaScannerConnection. */
    boolean scan(String path) {
        scanPaths.add(path);
        if (scanFails) return false;
        Row target = null;
        for (Row r : rows.values()) if (path.equals(r.path)) target = r;
        if (target == null) return false;
        if (scanCreatesDuplicate) {
            Row dup = new Row();
            dup.uri = target.uri + "-dup";
            dup.id = nextId++;
            dup.name = target.name;
            dup.relativePath = target.relativePath;
            dup.path = target.path;
            dup.pending = 0;
            dup.bytes = target.bytes;
            dup.dateTaken = target.dateTaken;
            rows.put(dup.uri, dup);
            return true;
        }
        if (scanPopulatesDate && target.bytes != null) {
            try {
                ExifInterface exif = new ExifInterface(new ByteArrayInputStream(target.bytes));
                String stamp = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
                if (stamp != null) {
                    SimpleDateFormat f = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US);
                    target.dateTaken = f.parse(stamp).getTime();
                }
            } catch (Exception e) {
                return false;
            }
        }
        // OPPO MediaProvider still reports the deprecated orientation column as 0.
        target.orientation = providerOrientation;
        return true;
    }

    private static Cursor cursor(String[] projection, final List<Row> list) {
        final String[] cols = projection != null ? projection : new String[]{
                MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME};
        return new Cursor() {
            int pos = -1;
            @Override public boolean moveToFirst() { pos = 0; return !list.isEmpty(); }
            @Override public boolean moveToNext() { return ++pos < list.size(); }
            @Override public int getColumnIndex(String c) {
                for (int i = 0; i < cols.length; i++) if (cols[i].equals(c)) return i;
                return -1;
            }
            private Row row() { return list.get(pos); }
            @Override public int getInt(int i) { return (int) getLong(i); }
            @Override public long getLong(int i) {
                String c = cols[i];
                Row r = row();
                if (MediaStore.Images.Media._ID.equals(c)) return r.id;
                if (MediaStore.Images.Media.SIZE.equals(c)) return r.size;
                if (MediaStore.Images.Media.IS_PENDING.equals(c)) return r.pending;
                if (MediaStore.Images.Media.DATE_TAKEN.equals(c)) return r.dateTaken;
                if (MediaStore.Images.Media.DATE_ADDED.equals(c)) return r.dateAdded;
                if (MediaStore.Images.Media.DATE_MODIFIED.equals(c)) return r.dateModified;
                if (MediaStore.Images.Media.ORIENTATION.equals(c)) return r.orientation;
                return 0;
            }
            @Override public String getString(int i) {
                String c = cols[i];
                Row r = row();
                if (MediaStore.Images.Media.DISPLAY_NAME.equals(c)) return r.name;
                if (MediaStore.Images.Media.RELATIVE_PATH.equals(c)) return r.relativePath;
                if (MediaStore.Images.Media.MIME_TYPE.equals(c)) return r.mime;
                if (MediaStore.Images.Media.DATA.equals(c)) return r.path;
                return null;
            }
            @Override public void close() {}
        };
    }
}