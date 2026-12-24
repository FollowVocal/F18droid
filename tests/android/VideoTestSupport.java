// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Host-mock support for R117.6 MOV container and MediaStore video sync tests. */
final class VideoTestSupport {
    static final class Row {
        String name, mime, path;
        long date, duration;
        int width, height, pending = 1;
        byte[] bytes;
        int writes, verifies;
    }

    static final class FakeSink implements CameraVideoGallery.Sink {
        final Map<String, Row> rows = new HashMap<>();
        final List<String> deleted = new ArrayList<>();
        int failInsert, failWrite, failVerify, failCommit;
        int inserts, writes, verifies, commits;
        private int nextId = 1;

        @Override public String insertPending(String displayName, String relativePath, String mimeType,
                                              long dateTakenMillis, long durationMs, int width, int height)
                throws Exception {
            inserts++;
            if (failInsert > 0 && --failInsert == 0) throw new IOException("insert failed");
            String uri = "content://media/external/video/media/" + nextId++;
            Row r = new Row();
            r.name = displayName; r.path = relativePath; r.mime = mimeType; r.date = dateTakenMillis;
            r.duration = durationMs; r.width = width; r.height = height;
            rows.put(uri, r);
            return uri;
        }
        @Override public void write(String uri, byte[] mov) throws Exception {
            writes++;
            if (failWrite > 0 && --failWrite == 0) throw new IOException("write failed");
            rows.get(uri).bytes = mov.clone();
            rows.get(uri).writes++;
        }
        @Override public void verify(String uri, long expectedBytes, String expectedSha256) throws Exception {
            verifies++;
            if (failVerify > 0 && --failVerify == 0) throw new IOException("verify failed");
            Row r = rows.get(uri);
            if (r == null || r.bytes == null || r.bytes.length != expectedBytes)
                throw new IOException("size mismatch");
            if (!CameraVideoGallery.sha256(r.bytes).equals(expectedSha256))
                throw new IOException("sha mismatch");
        }
        @Override public void commit(String uri) throws Exception {
            commits++;
            if (failCommit > 0 && --failCommit == 0) throw new IOException("commit failed");
            Row r = rows.get(uri);
            if (r != null) r.pending = 0;
        }
        @Override public void delete(String uri) {
            rows.remove(uri);
            deleted.add(uri);
        }
    }

    static final class FakeDedup implements CameraVideoGallery.Dedup {
        final Set<String> seen = new HashSet<>();
        @Override public boolean seen(String captureId) { return seen.contains(captureId); }
        @Override public void record(String captureId, String uri) { seen.add(captureId); }
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static byte[] box(String type, byte[]... parts) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] p : parts) body.write(p, 0, p.length);
        byte[] payload = body.toByteArray();
        byte[] out = new byte[8 + payload.length];
        put32(out, 0, 8 + payload.length);
        for (int i = 0; i < 4; i++) out[4 + i] = (byte) type.charAt(i);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static void put16(byte[] b, int o, int v) { b[o] = (byte) (v >> 8); b[o + 1] = (byte) v; }
    private static void put32(byte[] b, int o, long v) {
        b[o] = (byte) (v >> 24); b[o + 1] = (byte) (v >> 16);
        b[o + 2] = (byte) (v >> 8); b[o + 3] = (byte) v;
    }
    private static byte[] u16(int v) { byte[] b = new byte[2]; put16(b, 0, v); return b; }
    private static byte[] u32(long v) { byte[] b = new byte[4]; put32(b, 0, v); return b; }
    private static byte[] bytes(int fill, int n) {
        byte[] b = new byte[n]; for (int i = 0; i < n; i++) b[i] = (byte) (fill + i); return b;
    }

    static class Spec {
        String brand = "qt  ";
        int timescale = 600, duration = 120;
        int sampleCount = 2;
        int[] deltas = {60, 60};          // one entry per delta sample
        int[] sizes = {20, 10};
        int samplesPerChunk = 1;
        int width = 1920, height = 1080;
        int avcLengthSizeMinusOne = 3;
        int spsCount = 1, ppsCount = 1;
        int spsLen = 8, ppsLen = 4;
        int profile = 0x64, level = 0x28;
        int keyframes = 1;
        boolean omitMoov, omitMdat, omitFtyp, truncateMoov, badMdatOffset;
        boolean badStszSample, badStssOrder, zeroSttsDelta;
        long mdatOffsetDelta;
        int creationSec = 3799440000L > Integer.MAX_VALUE ? 0 : 0; // 2026 via long below
        long creationSeconds = 3879360000L; // 2026-12-24 in Apple epoch approximation
    }

    static byte[] build(Spec s) {
        byte[] payload = new byte[0];
        // Build sample payload from sizes, each sample starts with a 4-byte AVCC length.
        List<byte[]> samples = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < s.sampleCount; i++) {
            int sz = s.sizes[Math.min(i, s.sizes.length - 1)];
            byte[] one = new byte[sz];
            put32(one, 0, sz - 4);
            one[4] = (byte) (i == 0 ? 0x65 : 0x41);
            for (int j = 5; j < sz; j++) one[j] = (byte) (i * 17 + j);
            samples.add(one);
            total += sz;
        }
        byte[] mdatPayload = new byte[total];
        int at = 0;
        for (byte[] one : samples) { System.arraycopy(one, 0, mdatPayload, at, one.length); at += one.length; }
        byte[] ftyp = box("ftyp", (s.brand + "\0\0\0\0" + s.brand).getBytes());
        byte[] mdat = box("mdat", mdatPayload);
        int mdatPayloadOffset = ftyp.length + 8;

        byte[] mvhdBody = new byte[96];
        put32(mvhdBody, 0, 0);
        put32(mvhdBody, 4, s.creationSeconds);
        put32(mvhdBody, 8, s.creationSeconds);
        put32(mvhdBody, 12, s.timescale);
        put32(mvhdBody, 16, s.duration);
        byte[] mvhd = box("mvhd", mvhdBody);

        byte[] mdhdBody = new byte[24];
        put32(mdhdBody, 0, 0);
        put32(mdhdBody, 4, s.creationSeconds);
        put32(mdhdBody, 8, s.creationSeconds);
        put32(mdhdBody, 12, s.timescale);
        put32(mdhdBody, 16, s.duration);
        put16(mdhdBody, 20, 0x55c4);
        byte[] mdhd = box("mdhd", mdhdBody);
        byte[] hdlr = box("hdlr", u32(0), u32(0), "vide".getBytes(), u32(0), u32(0), u32(0), new byte[]{0});

        byte[] avccBody = new byte[64];
        int ap = 0;
        avccBody[ap++] = 1;
        avccBody[ap++] = (byte) s.profile;
        avccBody[ap++] = 0;
        avccBody[ap++] = (byte) s.level;
        avccBody[ap++] = (byte) (0xFC | (s.avcLengthSizeMinusOne & 3));
        avccBody[ap++] = (byte) (0xE0 | (s.spsCount & 0x1F));
        for (int i = 0; i < s.spsCount; i++) {
            put16(avccBody, ap, s.spsLen); ap += 2;
            for (int j = 0; j < s.spsLen; j++) avccBody[ap++] = (byte) (0x67 + j);
        }
        if (s.ppsCount > 0) {
            avccBody[ap++] = (byte) s.ppsCount;
            for (int i = 0; i < s.ppsCount; i++) {
                put16(avccBody, ap, s.ppsLen); ap += 2;
                for (int j = 0; j < s.ppsLen; j++) avccBody[ap++] = (byte) (0x68 + j);
            }
        }
        byte[] avcc = box("avcC", java.util.Arrays.copyOf(avccBody, ap));
        byte[] visual = new byte[86];
        put32(visual, 0, 86 + avcc.length);
        System.arraycopy("avc1".getBytes(), 0, visual, 4, 4);
        put16(visual, 32, s.width);
        put16(visual, 34, s.height);
        put16(visual, 40, 0x18); // depth 24
        byte[] avc1 = cat(visual, avcc);
        byte[] stsd = box("stsd", u32(0), u32(1), avc1);

        byte[] sttsBody = new byte[8 + s.sampleCount * 8];
        put32(sttsBody, 0, 0); put32(sttsBody, 4, s.sampleCount);
        for (int i = 0; i < s.sampleCount; i++) {
            put32(sttsBody, 8 + i * 8, 1);
            put32(sttsBody, 12 + i * 8, s.zeroSttsDelta ? 0 : s.deltas[Math.min(i, s.deltas.length - 1)]);
        }
        byte[] stts = box("stts", sttsBody);

        int chunks = (s.sampleCount + s.samplesPerChunk - 1) / s.samplesPerChunk;
        byte[] stscBody = new byte[20];
        put32(stscBody, 0, 0); put32(stscBody, 4, 1);
        put32(stscBody, 8, 1); put32(stscBody, 12, s.samplesPerChunk);
        byte[] stsc = box("stsc", stscBody);

        byte[] stszBody = new byte[12 + s.sampleCount * 4];
        put32(stszBody, 0, 0); put32(stszBody, 4, 0); put32(stszBody, 8, s.sampleCount);
        for (int i = 0; i < s.sampleCount; i++) {
            long sz = s.sizes[Math.min(i, s.sizes.length - 1)];
            put32(stszBody, 12 + i * 4, s.badStszSample && i == 1 ? 0 : sz);
        }
        byte[] stsz = box("stsz", stszBody);

        byte[] stcoBody = new byte[8 + chunks * 4];
        put32(stcoBody, 0, 0); put32(stcoBody, 4, chunks);
        int sampleAt = 0;
        long off = mdatPayloadOffset + s.mdatOffsetDelta;
        for (int c = 0; c < chunks; c++) {
            put32(stcoBody, 8 + c * 4, off);
            int n = 0;
            while (sampleAt < s.sampleCount && n < s.samplesPerChunk) {
                off += s.sizes[Math.min(sampleAt, s.sizes.length - 1)]; sampleAt++; n++;
            }
        }
        byte[] stco = box("stco", stcoBody);

        int kf = Math.max(1, Math.min(s.keyframes, s.sampleCount));
        byte[] stssBody = new byte[8 + kf * 4];
        put32(stssBody, 0, 0); put32(stssBody, 4, kf);
        for (int i = 0; i < kf; i++) put32(stssBody, 8 + i * 4, s.badStssOrder ? kf - i : i + 1);
        byte[] stss = box("stss", stssBody);

        byte[] stbl = box("stbl", stsd, stts, stsc, stsz, stco, stss);
        byte[] dinf = box("dinf", new byte[0]);
        byte[] minf = box("minf", dinf, stbl);
        byte[] mdia = box("mdia", mdhd, hdlr, minf);
        byte[] tkhd = box("tkhd", new byte[84]);
        byte[] trak = box("trak", tkhd, mdia);
        byte[] moov = box("moov", mvhd, trak);
        if (s.truncateMoov) moov = java.util.Arrays.copyOf(moov, moov.length - 7);
        byte[] head = s.omitFtyp ? new byte[0] : ftyp;
        byte[] media = s.omitMdat ? new byte[0] : mdat;
        byte[] meta = s.omitMoov ? new byte[0] : moov;
        return cat(head, media, meta);
    }

    static byte[] validMov() { return build(new Spec()); }

    static byte[] findAndReplace(byte[] data, byte[] from, byte[] to) {
        byte[] out = data.clone();
        outer:
        for (int i = 0; i <= out.length - from.length; i++) {
            for (int j = 0; j < from.length; j++) if (out[i + j] != from[j]) continue outer;
            System.arraycopy(to, 0, out, i, to.length);
            return out;
        }
        throw new AssertionError("pattern not found");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}