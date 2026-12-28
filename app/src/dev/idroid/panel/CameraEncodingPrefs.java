// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the guest Camera format preference from
 * private/var/mobile/Library/Preferences/com.apple.camera.plist.
 *
 * CAMUserPreferenceCaptureEncodingBehavior: 0 = High Efficiency (HEIF), 1 = Most Compatible (JPEG).
 * The file is a binary plist written by the guest's Preferences daemon; parse just enough of
 * the bplist00 object table to read that one integer.
 */
final class CameraEncodingPrefs {
    private static final String KEY = "CAMUserPreferenceCaptureEncodingBehavior";

    private CameraEncodingPrefs() {}

    static File cameraPrefsFile(Context context) {
        File root = new File(Device.current(context).home(context), "root");
        return new File(root, "private/var/mobile/Library/Preferences/com.apple.camera.plist");
    }

    /** True when the camera is set to High Efficiency, i.e. expects HEIC stills. */
    static boolean isHighEfficiency(Context context) {
        // Only D93 has the host HEIF backend and guest importer enabled so far.
        if (Device.current(context) != Device.IPHONE16PRO) return false;
        File file = cameraPrefsFile(context);
        if (!file.isFile()) return true; // fresh guest defaults to High Efficiency
        try {
            byte[] data = readAll(file);
            Integer value = parseValue(data);
            return value == null || value == 0;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static byte[] readAll(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) Math.min(file.length(), 1 << 20)];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off == data.length) return data;
            byte[] trimmed = new byte[off];
            System.arraycopy(data, 0, trimmed, 0, off);
            return trimmed;
        }
    }

    private static Integer parseValue(byte[] data) {
        if (data.length >= 8 && data[0] == 'b' && data[1] == 'p' && data[2] == 'l' && data[3] == 'i'
                && data[4] == 's' && data[5] == 't' && data[6] == '0' && data[7] == '0') {
            return parseBinary(data);
        }
        String text = new String(data, StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("<key>" + KEY + "</key>\\s*<integer>(-?\\d+)</integer>").matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    private static Integer parseBinary(byte[] data) {
        int len = data.length;
        if (len < 40) return null;
        int offsetSize = data[len - 26] & 0xFF;
        int objectRefSize = data[len - 25] & 0xFF;
        long numObjects = beLong(data, len - 24);
        long top = beLong(data, len - 8);
        if (offsetSize < 1 || offsetSize > 8 || objectRefSize < 1 || objectRefSize > 4
                || numObjects <= 0 || top < 0 || top >= numObjects) return null;
        long table = (long) len - 32 - (long) offsetSize * numObjects;
        if (table < 8) return null;
        try {
            Object root = readObject(data, table, offsetSize, objectRefSize, (int) top, 0);
            if (!(root instanceof java.util.Map)) return null;
            Object v = ((java.util.Map<?, ?>) root).get(KEY);
            return v instanceof Integer ? (Integer) v : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Object readObject(byte[] d, long table, int offsetSize, int refSize, int index, int depth) {
        if (depth > 8 || index < 0) return null;
        long off = readUInt(d, table + (long) offsetSize * index, offsetSize);
        int pos = (int) off;
        int marker = d[pos] & 0xFF;
        int hi = marker >> 4, lo = marker & 0x0F;
        switch (hi) {
            case 0x1: { // int
                int n = 1 << lo;
                if (n == 1) return d[pos + 1] & 0xFF;
                if (n == 2) return (d[pos + 1] & 0xFF) << 8 | (d[pos + 2] & 0xFF);
                if (n == 4) return (int) beLong(d, pos + 1) & 0xFFFFFFFF;
                if (n == 8) return (int) beLong(d, pos + 1);
                return null;
            }
            case 0x5: { // ASCII string
                int n = lo < 0x0F ? lo : (int) beLong(d, pos + 1);
                int start = pos + 1 + (lo < 0x0F ? 0 : 8);
                return new String(d, start, n, StandardCharsets.US_ASCII);
            }
            case 0x6: { // UTF-16BE string
                int n = lo < 0x0F ? lo : (int) beLong(d, pos + 1);
                int start = pos + 1 + (lo < 0x0F ? 0 : 8);
                return new String(d, start, n * 2, StandardCharsets.UTF_16BE);
            }
            case 0xD: { // dict
                int count = lo < 0x0F ? lo : (int) beLong(d, pos + 1);
                int p = pos + 1 + (lo < 0x0F ? 0 : 8);
                java.util.Map<String, Object> map = new java.util.HashMap<>();
                int keysAt = p, valsAt = p + count * refSize;
                for (int i = 0; i < count; i++) {
                    int kRef = (int) readUInt(d, keysAt + (long) i * refSize, refSize);
                    int vRef = (int) readUInt(d, valsAt + (long) i * refSize, refSize);
                    Object k = readObject(d, table, offsetSize, refSize, kRef, depth + 1);
                    if (KEY.equals(k)) {
                        Object v = readObject(d, table, offsetSize, refSize, vRef, depth + 1);
                        map.put(KEY, v);
                    }
                }
                return map;
            }
            default:
                return null;
        }
    }

    private static long readUInt(byte[] d, long pos, int size) {
        long v = 0;
        for (int i = 0; i < size; i++) v = (v << 8) | (d[(int) pos + i] & 0xFF);
        return v;
    }

    private static long beLong(byte[] d, int pos) {
        return readUInt(d, pos, 8);
    }
}