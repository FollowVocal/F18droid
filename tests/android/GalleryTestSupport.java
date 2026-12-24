// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class GalleryTestSupport {
    static byte[] jpeg(int size, int fill) {
        if (size < 4) size = 4;
        byte[] b = new byte[size];
        b[0] = (byte) 0xFF; b[1] = (byte) 0xD8;
        for (int i = 2; i < size - 2; i++) b[i] = (byte) (fill + i);
        b[size - 2] = (byte) 0xFF; b[size - 1] = (byte) 0xD9;
        return b;
    }

    static final class Row {
        String name, mime, path;
        long date;
        int pending = 1;
        byte[] bytes;
        boolean committed;
    }

    static final class FakeSink implements CameraGallery.Sink {
        final Map<String, Row> rows = new HashMap<>();
        final List<String> deleted = new ArrayList<>();
        int failInsert, failWrite, failVerify, failCommit;
        int inserts, writes, verifies, commits;
        private int nextId = 1;

        @Override public String insertPending(String displayName, String relativePath,
                                              String mimeType, long dateTakenMillis) throws Exception {
            inserts++;
            if (failInsert > 0 && --failInsert == 0) throw new IOException("insert failed");
            String uri = "content://media/external/images/media/" + nextId++;
            Row r = new Row();
            r.name = displayName; r.path = relativePath; r.mime = mimeType; r.date = dateTakenMillis;
            rows.put(uri, r);
            return uri;
        }
        @Override public void write(String uri, byte[] jpeg) throws Exception {
            writes++;
            if (failWrite > 0 && --failWrite == 0) throw new IOException("write failed");
            rows.get(uri).bytes = jpeg.clone();
        }
        @Override public void verify(String uri, int expectedBytes) throws Exception {
            verifies++;
            if (failVerify > 0 && --failVerify == 0) throw new IOException("verify failed");
            Row r = rows.get(uri);
            if (r == null || r.bytes == null || r.bytes.length != expectedBytes)
                throw new IOException("verify mismatch");
            if (!CameraGallery.isValidJpeg(r.bytes)) throw new IOException("invalid jpeg");
        }
        @Override public void commit(String uri) throws Exception {
            commits++;
            if (failCommit > 0 && --failCommit == 0) throw new IOException("commit failed");
            Row r = rows.get(uri);
            r.pending = 0;
            r.committed = true;
        }
        @Override public void delete(String uri) {
            deleted.add(uri);
            rows.remove(uri);
        }
        int committedCount() {
            int n = 0;
            for (Row r : rows.values()) if (r.committed && r.pending == 0) n++;
            return n;
        }
    }

    static final class FakeDedup implements CameraGallery.Dedup {
        final Set<String> ids = new HashSet<>();
        final Map<String, String> uriByCapture = new HashMap<>();
        @Override public boolean seen(String captureId) { return ids.contains(captureId); }
        @Override public void record(String captureId, String uri) {
            ids.add(captureId); uriByCapture.put(captureId, uri);
        }
    }

    static CameraGallery.Result mirror(byte[] jpeg, long ts, int rot, boolean enabled,
                                       FakeSink sink, FakeDedup dedup, long now) {
        return CameraGallery.mirrorJpeg(jpeg, ts, rot, enabled, sink, dedup, now, null);
    }
}
