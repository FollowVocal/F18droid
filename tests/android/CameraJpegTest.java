// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class CameraJpegTest {
    public static void main(String[] args) {
        byte[] jpeg = new byte[]{ (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9 };

        // Reject malformed inputs without touching BitmapFactory.
        BitmapFactory.nextBitmap = null;
        assertNull(CameraJpeg.decodeToNv12Frame(null, 4, 4, 0, 1L));
        assertNull(CameraJpeg.decodeToNv12Frame(new byte[0], 4, 4, 0, 1L));
        assertNull(CameraJpeg.decodeToNv12Frame(jpeg, 0, 4, 0, 1L));
        assertNull(CameraJpeg.decodeToNv12Frame(jpeg, 3, 4, 0, 1L));
        assertNull(CameraJpeg.decodeToNv12Frame(jpeg, 4, 4, 0, 1L)); // decode returns null

        // Identity path: 4x2 ARGB gray -> NV12 wire frame with tag=1 and timestamp.
        BitmapFactory.nextBitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888);
        long ts = 0x0102030405060708L;
        byte[] frame = CameraJpeg.decodeToNv12Frame(jpeg, 4, 2, 0, ts);
        if (frame == null) throw new AssertionError("identity frame null");
        int expected = 1 + 8 + 4 * 2 * 3 / 2;
        if (frame.length != expected) throw new AssertionError("length=" + frame.length + " expected=" + expected);
        if (frame[0] != 1) throw new AssertionError("tag=" + frame[0]);
        long gotTs = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).getLong(1);
        if (gotTs != ts) throw new AssertionError("timestamp mismatch");
        for (int i = 9; i < 9 + 8; i++) {
            int y = frame[i] & 0xFF;
            if (y < 125 || y > 130) throw new AssertionError("expected gray luma ~128 got " + y);
        }
        for (int i = 9 + 8; i < frame.length; i++) {
            int uv = frame[i] & 0xFF;
            if (uv != 128) throw new AssertionError("expected neutral chroma 128 got " + uv);
        }

        // Rotation/rescale path still emits a valid wire frame with the same metadata.
        BitmapFactory.nextBitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888);
        byte[] rotated = CameraJpeg.decodeToNv12Frame(jpeg, 2, 4, 90, ts + 5);
        if (rotated == null || rotated.length != 1 + 8 + 2 * 4 * 3 / 2)
            throw new AssertionError("rotated frame invalid");
        if (ByteBuffer.wrap(rotated).order(ByteOrder.LITTLE_ENDIAN).getLong(1) != ts + 5)
            throw new AssertionError("rotated timestamp mismatch");

        System.out.println("CameraJpegTest: PASS");
    }

    private static void assertNull(byte[] v) {
        if (v != null) throw new AssertionError("expected null");
    }
}
