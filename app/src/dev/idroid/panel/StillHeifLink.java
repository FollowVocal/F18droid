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

/**
 * Generic Guest still-HEIF encode bridge (mode 11 on camera.sock, /dev/idroid-heif-encoder).
 * Reuses StillHeifEncoder (Android MediaCodec image/vnd.android.heic + MediaMuxer HEIF) and
 * CameraGallery device EXIF metadata (HeifExifInjector) without camera capture or Photos DB writes.
 * Each request is one self-contained connection with a unique temp file, always cleaned up.
 */
final class StillHeifLink {
    private static final String TAG = "iDroidHeifLink";
    private static final int MAGIC = 0x49484631; // "IHF1"
    private static final int MAX_SIDE = 8192;
    private static final long MAX_PIXEL_BYTES = 128L * 1024 * 1024;
    private static final long MAX_OUT_BYTES = 64L * 1024 * 1024;

    private StillHeifLink() {}

    static void serve(LocalSocket socket, Context context) {
        long start = SystemClock.elapsedRealtime();
        File tmp = null;
        String outcome = "unknown";
        int outW = 0, outH = 0;
        long outBytes = 0;
        try {
            socket.setSoTimeout(45000);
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
            File cacheDir = context != null ? context.getCacheDir() : null;
            tmp = File.createTempFile("heif-bridge-", ".heic", cacheDir);
            StillHeifEncoder.Result r = StillHeifEncoder.encodeNv12(toEncode, 0, encW, encH, quality, tmp);
            if (!r.ok) {
                writeError(out, 5, "host heif encode failed: " + r.error);
                outcome = "encode-failed";
                return;
            }
            try {
                CameraGallery.applyFileDeviceMetadata(tmp, Device.current(context),
                        System.currentTimeMillis(), 1, "heic");
            } catch (RuntimeException e) {
                Log.w(TAG, "EXIF metadata tagging skipped: " + e);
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
            outcome = "ok";
        } catch (IOException | RuntimeException e) {
            outcome = "error:" + e.getClass().getSimpleName();
            try {
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                writeError(out, 7, "bridge exception: " + e);
            } catch (Exception ignored) {}
        } finally {
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            Log.i(TAG, "still-heif bridge result=" + outcome + " out=" + outW + "x" + outH
                    + " bytes=" + outBytes + " elapsed_ms=" + (SystemClock.elapsedRealtime() - start));
        }
    }

    private static void writeError(DataOutputStream out, int code, String msg) throws IOException {
        byte[] b = msg.getBytes("UTF-8");
        if (b.length > 4096) b = new String(msg.substring(0, 512)).getBytes("UTF-8");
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
