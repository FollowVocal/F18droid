// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import android.net.LocalSocket;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * Generic Guest still-HEIF encode bridge (mode 11 on camera.sock, /dev/idroid-heif-encoder).
 * Reuses StillHeifEncoder (Android MediaCodec image/vnd.android.heic + MediaMuxer HEIF)
 * without camera capture, mic/torch access, Photos DB writes or overwriting device EXIF.
 *
 * Capacity controls (P0-B):
 *  - global active encoder concurrency bounded by MAX_CONCURRENT (2) with fair bounded waiting;
 *  - bounded pending queue (MAX_PENDING) and bounded wait (MAX_WAIT_MS): excess returns status 8;
 *  - cumulative reserved input+rotation+output byte budget (MAX_RESERVED_BYTES);
 *  - input payload socket read timeout bounded to 15s so stalled peers cannot hold a slot for 45s;
 *  - permits, reserved bytes, socket and per-request temp file are all released in finally.
 */
final class StillHeifLink {
    private static final String TAG = "iDroidHeifLink";
    private static final int MAGIC = 0x49484631; // "IHF1"
    private static final int MAX_SIDE = 8192;
    private static final long MAX_PIXEL_BYTES = 128L * 1024 * 1024;
    private static final long MAX_OUT_BYTES = 64L * 1024 * 1024;

    static final int MAX_CONCURRENT = 2;
    static final int MAX_PENDING = 8;
    static final long MAX_WAIT_MS = 4000L;
    static final long MAX_RESERVED_BYTES = 320L * 1024 * 1024;
    private static final int INPUT_READ_TIMEOUT_MS = 15000;

    private static final Object LOCK = new Object();
    private static final Set<LocalSocket> activeSockets = new HashSet<>();
    private static int activeCount;
    private static int waitingCount;
    private static long reservedBytes;
    private static int peakActive;
    private static long servedTotal;
    private static long rejectedBusyTotal;

    private StillHeifLink() {}

    /** Close active bridge sockets on Host CameraLink teardown (not on camera-switch disable). */
    static void closeAll() {
        ArrayList<LocalSocket> copy;
        synchronized (LOCK) {
            copy = new ArrayList<>(activeSockets);
        }
        for (LocalSocket s : copy) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    static String statsSnapshot() {
        synchronized (LOCK) {
            return "active=" + activeCount + " waiting=" + waitingCount
                    + " peak_active=" + peakActive
                    + " reserved_mb=" + (reservedBytes / (1024 * 1024))
                    + " served_total=" + servedTotal + " rejected_busy_total=" + rejectedBusyTotal;
        }
    }

    private static final class Permit {
        final long bytes;
        boolean held;
        Permit(long bytes) { this.bytes = bytes; }
    }

    private static boolean acquire(Permit permit) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + MAX_WAIT_MS;
        synchronized (LOCK) {
            if (activeCount >= MAX_CONCURRENT && waitingCount >= MAX_PENDING) {
                rejectedBusyTotal++;
                return false; // queue full: immediate explicit rejection, never unbounded
            }
            waitingCount++;
            try {
                while (activeCount >= MAX_CONCURRENT || reservedBytes + permit.bytes > MAX_RESERVED_BYTES) {
                    long rem = deadline - SystemClock.elapsedRealtime();
                    if (rem <= 0) {
                        rejectedBusyTotal++;
                        return false;
                    }
                    LOCK.wait(Math.min(rem, 200L));
                }
                activeCount++;
                reservedBytes += permit.bytes;
                permit.held = true;
                if (activeCount > peakActive) peakActive = activeCount;
                return true;
            } finally {
                waitingCount--;
            }
        }
    }

    private static void release(Permit permit) {
        synchronized (LOCK) {
            if (permit.held) {
                permit.held = false;
                activeCount--;
                reservedBytes -= permit.bytes;
                servedTotal++;
                LOCK.notifyAll();
            }
        }
    }

    static void serve(LocalSocket socket, Context context) {
        long start = SystemClock.elapsedRealtime();
        File tmp = null;
        String outcome = "unknown";
        int outW = 0, outH = 0;
        long outBytes = 0;
        Permit permit = null;
        try {
            synchronized (LOCK) { activeSockets.add(socket); }
            socket.setSoTimeout(INPUT_READ_TIMEOUT_MS);
            InputStream rawIn = socket.getInputStream();
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            byte[] hdr = new byte[20];
            readFully(rawIn, hdr, 0, 20);
            int magic = readBE32(hdr, 0);
            int w = readBE32(hdr, 4);
            int h = readBE32(hdr, 8);
            int quality = readBE32(hdr, 12);
            int degrees = readBE32(hdr, 16);
            if (magic != MAGIC || w < 32 || h < 32 || w > MAX_SIDE || h > MAX_SIDE
                    || (w & 1) != 0 || (h & 1) != 0
                    || (long) w * h * 3 / 2 > MAX_PIXEL_BYTES) {
                writeError(out, 2, "invalid dimensions or magic " + w + "x" + h);
                outcome = "bad-request";
                return;
            }
            if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) {
                writeError(out, 3, "unsupported rotation " + degrees);
                outcome = "bad-rotation";
                return;
            }
            if (quality <= 0) quality = 90;
            if (quality > 100) quality = 100;
            int nv12Size = w * h * 3 / 2;
            // Reserve input NV12 + optional rotated NV12 + HEIC/muxer transient headroom.
            long needBytes = nv12Size * 3L + 8L * 1024 * 1024;

            permit = new Permit(needBytes);
            long waitStart = SystemClock.elapsedRealtime();
            if (!acquire(permit)) {
                writeError(out, 8, "heif bridge busy: concurrency=" + MAX_CONCURRENT
                        + " capacity exhausted, retry later");
                outcome = "busy-rejected";
                return;
            }
            long waitedMs = SystemClock.elapsedRealtime() - waitStart;
            byte[] nv12 = new byte[nv12Size];
            readFully(rawIn, nv12, 0, nv12Size);
            byte[] rotated = StillHeifEncoder.rotateNv12(nv12, 0, w, h, degrees);
            byte[] toEncode = rotated != null ? rotated : nv12;
            int encW = (degrees == 90 || degrees == 270) ? h : w;
            int encH = (degrees == 90 || degrees == 270) ? w : h;
            outW = encW;
            outH = encH;

            if (!StillHeifEncoder.isAvailable()) {
                writeError(out, 4, "android heif encoder not available");
                outcome = "no-backend";
                return;
            }
            socket.setSoTimeout(45000);
            File cacheDir = context != null ? context.getCacheDir() : null;
            tmp = File.createTempFile("heif-bridge-", ".heic", cacheDir);
            StillHeifEncoder.Result r = StillHeifEncoder.encodeNv12(toEncode, 0, encW, encH, quality, tmp);
            if (!r.ok) {
                writeError(out, 5, "host heif encode failed: " + r.error);
                outcome = "encode-failed";
                return;
            }
            byte[] heic = readAllBytes(tmp, MAX_OUT_BYTES);
            if (heic.length < 16 || heic[4] != 'f' || heic[5] != 't' || heic[6] != 'y' || heic[7] != 'p') {
                writeError(out, 6, "backend output is not HEIF/ftyp");
                outcome = "bad-container";
                return;
            }
            out.writeInt(0);
            out.writeInt(encW);
            out.writeInt(encH);
            out.writeInt(heic.length);
            out.write(heic, 0, heic.length);
            out.flush();
            outBytes = heic.length;
            outcome = "ok" + (waitedMs > 0 ? "(waited_ms=" + waitedMs + ")" : "");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            outcome = "interrupted";
            try {
                writeError(new DataOutputStream(socket.getOutputStream()), 8, "interrupted while waiting");
            } catch (Exception ignored) {}
        } catch (IOException | RuntimeException e) {
            outcome = "error:" + e.getClass().getSimpleName();
            try {
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                writeError(out, 7, "bridge exception: " + e);
            } catch (Exception ignored) {}
        } finally {
            release(permit);
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            synchronized (LOCK) { activeSockets.remove(socket); }
            Log.i(TAG, "still-heif bridge result=" + outcome + " out=" + outW + "x" + outH
                    + " bytes=" + outBytes + " elapsed_ms=" + (SystemClock.elapsedRealtime() - start)
                    + " | " + statsSnapshot());
        }
    }

    private static void writeError(DataOutputStream out, int code, String msg) throws IOException {
        byte[] b = msg.getBytes("UTF-8");
        if (b.length > 4096) b = msg.substring(0, 512).getBytes("UTF-8");
        out.writeInt(code < 0 ? -code : code);
        out.writeInt(0);
        out.writeInt(0);
        out.writeInt(b.length);
        out.write(b, 0, b.length);
        out.flush();
    }

    private static int readBE32(byte[] p, int off) {
        return ((p[off] & 0xff) << 24) | ((p[off + 1] & 0xff) << 16)
                | ((p[off + 2] & 0xff) << 8) | (p[off + 3] & 0xff);
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int at = off;
        while (at < off + len) {
            int n = in.read(buf, at, off + len - at);
            if (n < 0) throw new IOException("EOF after " + (at - off) + "/" + len + " bytes");
            at += n;
        }
    }

    private static byte[] readAllBytes(File f, long cap) throws IOException {
        long len = f.length();
        if (len <= 0 || len > cap) throw new IOException("unexpected output file size " + len);
        byte[] data = new byte[(int) len];
        try (FileInputStream in = new FileInputStream(f)) {
            readFully(in, data, 0, data.length);
        }
        return data;
    }
}
