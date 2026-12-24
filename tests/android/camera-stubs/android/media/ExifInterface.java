package android.media;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Offline EXIF stand-in. Real Android uses android.media.ExifInterface on the gallery copy;
 * this stub persists key=value metadata in a synthetic JPEG trailer so tests can read the
 * exact attributes back and verify JPEG SOI/EOI and pixel bytes are preserved.
 */
public class ExifInterface {
    public static final int ORIENTATION_UNDEFINED = 0;
    public static final int ORIENTATION_NORMAL = 1;
    public static final int ORIENTATION_FLIP_HORIZONTAL = 2;
    public static final int ORIENTATION_ROTATE_180 = 3;
    public static final int ORIENTATION_FLIP_VERTICAL = 4;
    public static final int ORIENTATION_TRANSPOSE = 5;
    public static final int ORIENTATION_ROTATE_90 = 6;
    public static final int ORIENTATION_TRANSVERSE = 7;
    public static final int ORIENTATION_ROTATE_270 = 8;
    public static final String TAG_ORIENTATION = "Orientation";
    public static final String TAG_MAKE = "Make";
    public static final String TAG_MODEL = "Model";
    public static final String TAG_SOFTWARE = "Software";
    public static final String TAG_DATETIME = "DateTime";
    public static final String TAG_DATETIME_ORIGINAL = "DateTimeOriginal";
    public static final String TAG_DATETIME_DIGITIZED = "DateTimeDigitized";
    public static final String TAG_OFFSET_TIME = "OffsetTime";
    public static final String TAG_OFFSET_TIME_ORIGINAL = "OffsetTimeOriginal";
    public static final String TAG_OFFSET_TIME_DIGITIZED = "OffsetTimeDigitized";
    public static final String TAG_IMAGE_WIDTH = "ImageWidth";
    public static final String TAG_IMAGE_LENGTH = "ImageLength";
    public static final String TAG_EXPOSURE_TIME = "ExposureTime";
    public static final String TAG_ISO_SPEED_RATINGS = "ISOSpeedRatings";
    public static final String TAG_WHITE_BALANCE = "WhiteBalance";
    public static final String TAG_FOCAL_LENGTH = "FocalLength";
    private static final String MARKER = "\nF18EXIF\n";
    public static int nextOrientation = ORIENTATION_NORMAL;
    private final Map<String, String> attrs = new LinkedHashMap<>();
    private int orientation = ORIENTATION_NORMAL;
    private String path;

    public ExifInterface(InputStream in) throws IOException {
        byte[] bytes = readAll(in);
        load(bytes);
    }
    public ExifInterface(String filename) throws IOException {
        path = filename;
        load(readFile(filename));
    }
    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096]; int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        return out.toByteArray();
    }
    private static byte[] readFile(String filename) throws IOException {
        File f = new File(filename);
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return b;
    }
    private void load(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.ISO_8859_1);
        int idx = s.lastIndexOf(MARKER);
        if (idx >= 0) {
            int end = s.length();
            if (end >= 2 && (s.charAt(end - 2) & 0xFF) == 0xFF && (s.charAt(end - 1) & 0xFF) == 0xD9)
                end -= 2;
            String block = s.substring(idx + MARKER.length(), end);
            for (String line : block.split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0) attrs.put(line.substring(0, eq), line.substring(eq + 1));
            }
        }
        String o = attrs.get(TAG_ORIENTATION);
        orientation = o != null ? Integer.parseInt(o) : nextOrientation;
    }
    public String getAttribute(String tag) { return attrs.get(tag); }
    public int getAttributeInt(String tag, int defaultValue) {
        if (TAG_ORIENTATION.equals(tag)) {
            String v = attrs.get(tag);
            return v != null ? Integer.parseInt(v) : orientation;
        }
        String v = attrs.get(tag);
        if (v == null) return defaultValue;
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return defaultValue; }
    }
    public void setAttribute(String tag, String value) {
        attrs.put(tag, value);
        if (TAG_ORIENTATION.equals(tag)) orientation = Integer.parseInt(value);
    }
    public void saveAttributes() throws IOException {
        if (path == null) return;
        byte[] old = readFile(path);
        String s = new String(old, StandardCharsets.ISO_8859_1);
        int idx = s.lastIndexOf(MARKER);
        int end = old.length;
        if (end >= 2 && (old[end - 2] & 0xFF) == 0xFF && (old[end - 1] & 0xFF) == 0xD9) end -= 2;
        if (idx >= 0 && idx < end) end = idx;
        StringBuilder sb = new StringBuilder(MARKER);
        for (Map.Entry<String, String> e : attrs.entrySet())
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        byte[] block = sb.toString().getBytes(StandardCharsets.ISO_8859_1);
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(old, 0, end);
            out.write(block);
            out.write(0xFF); out.write(0xD9);
        }
    }
}
