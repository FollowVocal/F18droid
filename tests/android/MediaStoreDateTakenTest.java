// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.Resources;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** HOST MOCK MediaStore: insert + commit write/read DATE_TAKEN, DATE_ADDED, DATE_MODIFIED. */
public final class MediaStoreDateTakenTest {
    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = 36;
        FakeResolver resolver = new FakeResolver();
        Context context = new Context() {
            @Override public <T> T getSystemService(Class<T> c) { return null; }
            @Override public Resources getResources() { return null; }
            @Override public int checkSelfPermission(String p) { return 0; }
            @Override public void requestPermissions(String[] p, int r) {}
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
        long taken = 1700000123456L;
        CameraGallery.MediaStoreSink sink = new CameraGallery.MediaStoreSink(context);
        byte[] jpeg = GalleryTestSupport.jpeg(512, 1);
        String uri = sink.insertPending("IMG_test_F18droid.jpg", CameraGallery.RELATIVE_PATH,
                CameraGallery.MIME_TYPE, taken);
        if (uri == null) throw new AssertionError("insert failed");
        Map<String, Object> row = resolver.rows.get(uri);
        if (!Long.valueOf(taken).equals(row.get(MediaStore.Images.Media.DATE_TAKEN))
                || !Long.valueOf(taken / 1000).equals(row.get(MediaStore.Images.Media.DATE_ADDED))
                || !Long.valueOf(taken / 1000).equals(row.get(MediaStore.Images.Media.DATE_MODIFIED)))
            throw new AssertionError("insert date columns wrong: " + row);
        sink.write(uri, jpeg);
        sink.verify(uri, jpeg.length);
        sink.commit(uri);
        row = resolver.rows.get(uri);
        if (!Long.valueOf(taken).equals(row.get(MediaStore.Images.Media.DATE_TAKEN)))
            throw new AssertionError("DATE_TAKEN not readable after commit: " + row);
        if (!Long.valueOf(taken / 1000).equals(row.get(MediaStore.Images.Media.DATE_ADDED))
                || !Long.valueOf(taken / 1000).equals(row.get(MediaStore.Images.Media.DATE_MODIFIED)))
            throw new AssertionError("DATE_ADDED/MODIFIED mismatch after commit");
        if (!Integer.valueOf(0).equals(row.get(MediaStore.Images.Media.IS_PENDING)))
            throw new AssertionError("IS_PENDING not cleared");
        System.out.println("MediaStoreDateTakenTest: PASS");
    }

    static final class FakeResolver extends ContentResolver {
        final Map<String, Map<String, Object>> rows = new HashMap<>();
        final Map<String, byte[]> bytes = new HashMap<>();
        int nextId = 1;
        @Override public Uri insert(Uri uri, ContentValues values) {
            String u = "content://media/external/images/media/" + nextId++;
            Map<String, Object> row = new HashMap<>(values.values);
            row.put(MediaStore.Images.Media._ID, nextId);
            rows.put(u, row);
            return Uri.parse(u);
        }
        @Override public OutputStream openOutputStream(Uri uri, String mode) {
            return new ByteArrayOutputStream() {
                @Override public void close() throws IOException { bytes.put(uri.toString(), toByteArray()); }
            };
        }
        @Override public InputStream openInputStream(Uri uri) {
            byte[] b = bytes.get(uri.toString());
            return b == null ? null : new ByteArrayInputStream(b);
        }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
            Map<String, Object> row = rows.get(uri.toString());
            if (row == null) return 0;
            for (String k : values.values.keySet()) row.put(k, values.values.get(k));
            return 1;
        }
        @Override public int delete(Uri uri, String selection, String[] args) {
            bytes.remove(uri.toString());
            return rows.remove(uri.toString()) == null ? 0 : 1;
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
            Map<String, Object> row = rows.get(uri.toString());
            if (row == null) return null;
            final List<String> cols = new ArrayList<>();
            if (projection != null) for (String p : projection) cols.add(p);
            final Map<String, Object> r = row;
            return new Cursor() {
                @Override public boolean moveToFirst() { return true; }
                @Override public int getColumnIndex(String c) { return cols.indexOf(c); }
                @Override public int getInt(int i) { Object v = r.get(cols.get(i)); return v instanceof Number ? ((Number) v).intValue() : 0; }
                @Override public long getLong(int i) { Object v = r.get(cols.get(i)); return v instanceof Number ? ((Number) v).longValue() : 0; }
                @Override public String getString(int i) { Object v = r.get(cols.get(i)); return v == null ? null : String.valueOf(v); }
                @Override public void close() {}
            };
        }
    }
}
