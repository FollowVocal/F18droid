// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.media.ExifInterface;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Adds a standard HEIF Exif item to a HEIC file produced by MediaMuxer without re-encoding
 * pixels. MediaMuxer's HEIF writer emits no Exif item and android.media.ExifInterface can read
 * but not save HEIC. The injector appends one Exif item (item id max+1), registers it in iinf
 * and iloc, links it from the primary item through an iref cdsc reference, and consumes the
 * same number of bytes from the existing meta-level free box so every existing iloc extent
 * offset and the original mdat location stay unchanged. The Exif payload itself lives in a
 * second top-level mdat appended at EOF.
 */
final class HeifExifInjector {
    private static final String TAG = "iDroidCamera";
    private static final int EXIF_ITEM_EXTRA = 2 + 2 + 2 + 2 + 4 + 4; // v1 iloc entry
    private static final int INFEE_SIZE = 21;
    private static final int CDSC_SIZE = 14;
    private static final int META_GROWTH = EXIF_ITEM_EXTRA + INFEE_SIZE + CDSC_SIZE;

    // Minimal valid 1x1 JPEG used only to let platform ExifInterface build a TIFF block.
    private static final String TEMPLATE_JPEG_B64 = "/9j/4AAQSkZJRgABAQAASABIAAD/4QBMRXhpZgAATU0AKgAAAAgAAYdpAAQAAAABAAAAGgAAAAAAA6ABAAMAAAABAAEAAKACAAQAAAABAAAAEKADAAQAAAABAAAAEAAAAAD/7QA4UGhvdG9zaG9wIDMuMAA4QklNBAQAAAAAAAA4QklNBCUAAAAAABDUHYzZjwCyBOmACZjs+EJ+/8AAEQgAEAAQAwEiAAIRAQMRAf/EAB8AAAEFAQEBAQEBAAAAAAAAAAABAgMEBQYHCAkKC//EALUQAAIBAwMCBAMFBQQEAAABfQECAwAEEQUSITFBBhNRYQcicRQygZGhCCNCscEVUtHwJDNicoIJChYXGBkaJSYnKCkqNDU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6g4SFhoeIiYqSk5SVlpeYmZqio6Slpqeoqaqys7S1tre4ubrCw8TFxsfIycrS09TV1tfY2drh4uPk5ebn6Onq8fLz9PX29/j5+v/EAB8BAAMBAQEBAQEBAQEAAAAAAAABAgMEBQYHCAkKC//EALURAAIBAgQEAwQHBQQEAAECdwABAgMRBAUhMQYSQVEHYXETIjKBCBRCkaGxwQkjM1LwFWJy0QoWJDThJfEXGBkaJicoKSo1Njc4OTpDREVGR0hJSlNUVVZXWFlaY2RlZmdoaWpzdHV2d3h5eoKDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uLj5OXm5+jp6vLz9PX29/j5+v/bAEMAAgICAgICAwICAwUDAwMFBgUFBQUGCAYGBgYGCAoICAgICAgKCgoKCgoKCgwMDAwMDA4ODg4ODw8PDw8PDw8PD//bAEMBAgICBAQEBwQEBxALCQsQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEP/dAAQAAf/aAAwDAQACEQMRAD8A/fyiiigD/9k=";

    private HeifExifInjector() {}

    static boolean inject(File file, Device guest, long captureTimeMillis) {
        try {
            byte[] original = readAll(file);
            byte[] tiff = buildTiff(guest, captureTimeMillis);
            if (tiff == null || tiff.length == 0) return false;
            // HEIF Exif item: 4-byte offset to TIFF header, followed by Exif data block
            // ("Exif\0\0" + TIFF). Stagefright MediaMetadataRetriever reports the offset
            // just past the 4-byte field and android.media.ExifInterface expects the
            // identifier at that position.
            byte[] exifItem = new byte[10 + tiff.length];
            putU32(exifItem, 0, 6);
            exifItem[4] = 'E'; exifItem[5] = 'x'; exifItem[6] = 'i'; exifItem[7] = 'f';
            exifItem[8] = 0; exifItem[9] = 0;
            System.arraycopy(tiff, 0, exifItem, 10, tiff.length);
            byte[] out = injectBytes(original, exifItem);
            if (out == null) {
                Log.w(TAG, "camera-metadata heic inject unsupported layout size=" + original.length);
                return false;
            }
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(out);
            }
            ExifInterface verify = new ExifInterface(file.getAbsolutePath());
            String make = verify.getAttribute(ExifInterface.TAG_MAKE);
            String model = verify.getAttribute(ExifInterface.TAG_MODEL);
            String software = verify.getAttribute(ExifInterface.TAG_SOFTWARE);
            Log.i(TAG, "camera-metadata heic exif item id appended bytes=" + exifItem.length
                    + " file=" + original.length + "->" + out.length
                    + " readback_make=" + make + " model=" + model + " software=" + software);
            return VirtualCameraMetadata.MAKE.equals(make)
                    && VirtualCameraMetadata.model(guest).equals(model)
                    && VirtualCameraMetadata.software(guest).equals(software);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "camera-metadata heic inject failed", e);
            return false;
        }
    }

    private static byte[] buildTiff(Device guest, long captureTimeMillis) throws IOException {
        final byte[] template;
        try {
            template = Base64.decode(TEMPLATE_JPEG_B64, Base64.DEFAULT);
        } catch (RuntimeException e) {
            Log.w(TAG, "camera-metadata heic template decode failed", e);
            return null;
        }
        File tmp = File.createTempFile("f18droid-heic-exif-", ".jpg");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(template);
            }
            java.util.TimeZone zone = java.util.TimeZone.getDefault();
            long millis = captureTimeMillis > 0 ? captureTimeMillis : System.currentTimeMillis();
            String stamp = CameraExifMetadata.localTimestamp(millis, zone);
            String offset = CameraExifMetadata.offsetString(millis, zone);
            ExifInterface exif = new ExifInterface(tmp.getAbsolutePath());
            exif.setAttribute(ExifInterface.TAG_MAKE, VirtualCameraMetadata.MAKE);
            exif.setAttribute(ExifInterface.TAG_MODEL, VirtualCameraMetadata.model(guest));
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, VirtualCameraMetadata.software(guest));
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));
            exif.setAttribute(ExifInterface.TAG_DATETIME, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp);
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, stamp);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset);
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset);
            exif.saveAttributes();
            byte[] jpeg = readAll(tmp);
            int pos = 2;
            while (pos + 4 <= jpeg.length && (jpeg[pos] & 0xFF) == 0xFF) {
                int marker = jpeg[pos + 1] & 0xFF;
                if (marker == 0xDA || marker == 0xD9) break;
                int len = ((jpeg[pos + 2] & 0xFF) << 8) | (jpeg[pos + 3] & 0xFF);
                int end = pos + 2 + len;
                if (end > jpeg.length) break;
                if (marker == 0xE1 && len > 8 && jpeg[pos + 4] == 'E' && jpeg[pos + 5] == 'x'
                        && jpeg[pos + 6] == 'i' && jpeg[pos + 7] == 'f'
                        && jpeg[pos + 8] == 0 && jpeg[pos + 9] == 0) {
                    byte[] tiff = new byte[end - (pos + 10)];
                    System.arraycopy(jpeg, pos + 10, tiff, 0, tiff.length);
                    return tiff;
                }
                pos = end;
            }
            return null;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static byte[] injectBytes(byte[] d, byte[] exifItem) {
        int metaStart = -1, metaEnd = -1, metaSize = 0;
        int pos = 0;
        while (pos + 8 <= d.length) {
            long size = u32(d, pos);
            if (size == 1) size = u64(d, pos + 8);
            if (size < 8 || pos + size > d.length) break;
            if (d[pos + 4] == 'm' && d[pos + 5] == 'e' && d[pos + 6] == 't' && d[pos + 7] == 'a') {
                metaStart = pos;
                metaSize = (int) size;
                metaEnd = pos + metaSize;
                break;
            }
            pos += (int) size;
        }
        if (metaStart < 0) return null;
        int version = d[metaStart + 8] & 0xFF;
        if (version != 0) return null;

        int primaryId = -1;
        int newItemId = -1;
        List<int[]> children = new ArrayList<>();
        int p = metaStart + 12;
        while (p + 8 <= metaEnd) {
            int size = (int) u32(d, p);
            if (size < 8 || p + size > metaEnd) return null;
            children.add(new int[]{p, size});
            p += size;
        }
        if (p != metaEnd) return null;

        for (int[] c : children) {
            int off = c[0], size = c[1];
            int type = fourcc(d, off + 4);
            if (type == fourcc("pitm")) {
                if (size < 14) return null;
                int v = d[off + 8] & 0xFF;
                primaryId = v == 0 ? u16(d, off + 12) : (int) u32(d, off + 12);
            } else if (type == fourcc("iloc")) {
                if (size < 16 || (d[off + 8] & 0xFF) != 1) return null;
                int sizes = d[off + 12] & 0xFF;
                int sizes2 = d[off + 13] & 0xFF;
                if ((sizes >> 4) != 4 || (sizes & 0xF) != 4 || (sizes2 >> 4) != 0 || (sizes2 & 0xF) != 0)
                    return null;
                int count = u16(d, off + 14);
                int q = off + 16;
                for (int i = 0; i < count; i++) {
                    if (q + 16 > off + size) return null;
                    int id = u16(d, q);
                    if (id > newItemId) newItemId = id;
                    q += 16;
                }
            }
        }
        if (primaryId < 0 || newItemId < 0) return null;
        newItemId += 1;
        if (newItemId > 0xFFFF) return null;

        // MediaMuxer places a top-level free box directly after meta. Consume META_GROWTH bytes
        // from that box so the original mdat stays at the same absolute file offset and every
        // existing iloc extent offset remains valid.
        if (metaEnd + 8 > d.length) return null;
        int freeSize = (int) u32(d, metaEnd);
        if (freeSize < META_GROWTH + 8 || metaEnd + freeSize > d.length
                || fourcc(d, metaEnd + 4) != fourcc("free")) return null;

        byte[] newMdat = new byte[8 + exifItem.length];
        putU32(newMdat, 0, newMdat.length);
        newMdat[4] = 'm'; newMdat[5] = 'd'; newMdat[6] = 'a'; newMdat[7] = 't';
        System.arraycopy(exifItem, 0, newMdat, 8, exifItem.length);
        long newExtentOffset = (long) d.length + 8;
        if (newExtentOffset > 0xFFFFFFFFL) return null;

        ByteArrayOutputStream metaBody = new ByteArrayOutputStream(metaSize);
        metaBody.write(d, metaStart + 8, 4); // full box version/flags
        int usedGrowth = 0;
        for (int i = 0; i < children.size(); i++) {
            int off = children.get(i)[0], size = children.get(i)[1];
            int type = fourcc(d, off + 4);
            byte[] box;
            if (type == fourcc("iinf")) {
                box = growIinf(d, off, size, newItemId);
                usedGrowth += box.length - size;
            } else if (type == fourcc("iloc")) {
                box = growIloc(d, off, size, newItemId, newExtentOffset, exifItem.length);
                usedGrowth += box.length - size;
            } else if (type == fourcc("iref")) {
                box = growIref(d, off, size, primaryId, newItemId);
                usedGrowth += box.length - size;
            } else {
                box = new byte[size];
                System.arraycopy(d, off, box, 0, size);
            }
            metaBody.write(box, 0, box.length);
        }
        if (usedGrowth != META_GROWTH) return null;
        if (metaBody.size() != metaSize - 8 + META_GROWTH) return null;

        int newMetaSize = metaSize + META_GROWTH;
        int newFreeSize = freeSize - META_GROWTH;
        byte[] out = new byte[d.length + newMdat.length];
        System.arraycopy(d, 0, out, 0, metaStart);
        byte[] metaHeader = new byte[8];
        putU32(metaHeader, 0, newMetaSize);
        metaHeader[4] = 'm'; metaHeader[5] = 'e'; metaHeader[6] = 't'; metaHeader[7] = 'a';
        System.arraycopy(metaHeader, 0, out, metaStart, 8);
        byte[] body = metaBody.toByteArray();
        System.arraycopy(body, 0, out, metaStart + 8, body.length);
        int newFreeStart = metaStart + newMetaSize;
        putU32(out, newFreeStart, newFreeSize);
        out[newFreeStart + 4] = 'f'; out[newFreeStart + 5] = 'r';
        out[newFreeStart + 6] = 'e'; out[newFreeStart + 7] = 'e';
        if (newFreeSize > 8) {
            System.arraycopy(d, metaEnd + 8, out, newFreeStart + 8, newFreeSize - 8);
        }
        int tailStart = metaEnd + freeSize;
        System.arraycopy(d, tailStart, out, tailStart, d.length - tailStart);
        System.arraycopy(newMdat, 0, out, d.length, newMdat.length);
        return out;
    }

    private static byte[] growIinf(byte[] d, int off, int size, int newItemId) {
        if ((d[off + 8] & 0xFF) != 0 || size < 14) return new byte[0];
        ByteArrayOutputStream b = new ByteArrayOutputStream(size + INFEE_SIZE);
        int count = u16(d, off + 12);
        byte[] hdr = new byte[14];
        System.arraycopy(d, off, hdr, 0, 14);
        putU32(hdr, 0, size + INFEE_SIZE);
        putU16(hdr, 12, count + 1);
        b.write(hdr, 0, hdr.length);
        b.write(d, off + 14, size - 14);
        byte[] infe = new byte[INFEE_SIZE];
        putU32(infe, 0, INFEE_SIZE);
        infe[4] = 'i'; infe[5] = 'n'; infe[6] = 'f'; infe[7] = 'e';
        // version 2, flags 0, item_ID, protection index 0, item_type Exif, empty item_name
        infe[8] = 2;
        putU16(infe, 12, newItemId);
        putU16(infe, 14, 0);
        infe[16] = 'E'; infe[17] = 'x'; infe[18] = 'i'; infe[19] = 'f';
        infe[20] = 0;
        b.write(infe, 0, infe.length);
        return b.toByteArray();
    }

    private static byte[] growIloc(byte[] d, int off, int size, int newItemId,
                                   long extentOffset, long extentLength) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(size + EXIF_ITEM_EXTRA);
        byte[] hdr = new byte[16];
        System.arraycopy(d, off, hdr, 0, 16);
        putU32(hdr, 0, size + EXIF_ITEM_EXTRA);
        putU16(hdr, 14, u16(d, off + 14) + 1);
        b.write(hdr, 0, hdr.length);
        b.write(d, off + 16, size - 16);
        byte[] entry = new byte[EXIF_ITEM_EXTRA];
        putU16(entry, 0, newItemId);
        putU16(entry, 2, 0); // construction_method 0
        putU16(entry, 4, 0); // data reference index 0 (this file)
        putU16(entry, 6, 1); // extent_count
        putU32(entry, 8, extentOffset);
        putU32(entry, 12, extentLength);
        b.write(entry, 0, entry.length);
        return b.toByteArray();
    }

    private static byte[] growIref(byte[] d, int off, int size, int primaryId, int exifItemId) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(size + CDSC_SIZE);
        byte[] hdr = new byte[12];
        System.arraycopy(d, off, hdr, 0, 12);
        putU32(hdr, 0, size + CDSC_SIZE);
        b.write(hdr, 0, hdr.length);
        b.write(d, off + 12, size - 12);
        byte[] cdsc = new byte[CDSC_SIZE];
        putU32(cdsc, 0, CDSC_SIZE);
        cdsc[4] = 'c'; cdsc[5] = 'd'; cdsc[6] = 's'; cdsc[7] = 'c';
        // Stagefright ItemReference parses cdsc with the metadata item as the source
        // (mItemId) and the described image as the target.
        putU16(cdsc, 8, exifItemId);
        putU16(cdsc, 10, 1);
        putU16(cdsc, 12, primaryId);
        b.write(cdsc, 0, cdsc.length);
        return b.toByteArray();
    }

    private static byte[] readAll(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            return off == data.length ? data : java.util.Arrays.copyOf(data, off);
        }
    }

    private static int fourcc(String s) {
        return (s.charAt(0) << 24) | (s.charAt(1) << 16) | (s.charAt(2) << 8) | s.charAt(3);
    }

    private static int fourcc(byte[] d, int off) {
        return ((d[off] & 0xFF) << 24) | ((d[off + 1] & 0xFF) << 16)
                | ((d[off + 2] & 0xFF) << 8) | (d[off + 3] & 0xFF);
    }

    private static long u32(byte[] d, int off) {
        return ((long) (d[off] & 0xFF) << 24) | ((long) (d[off + 1] & 0xFF) << 16)
                | ((long) (d[off + 2] & 0xFF) << 8) | (d[off + 3] & 0xFF);
    }

    private static long u64(byte[] d, int off) {
        return (u32(d, off) << 32) | u32(d, off + 4);
    }

    private static int u16(byte[] d, int off) {
        return ((d[off] & 0xFF) << 8) | (d[off + 1] & 0xFF);
    }

    private static void putU32(byte[] d, int off, long v) {
        d[off] = (byte) (v >>> 24); d[off + 1] = (byte) (v >>> 16);
        d[off + 2] = (byte) (v >>> 8); d[off + 3] = (byte) v;
    }

    private static void putU16(byte[] d, int off, int v) {
        d[off] = (byte) (v >>> 8); d[off + 1] = (byte) v;
    }
}