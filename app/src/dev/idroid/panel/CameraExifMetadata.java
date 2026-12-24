// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.media.ExifInterface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure EXIF/date/orientation calculations for the Gallery copy of a Camera2 JPEG.
 *
 * <p>The Camera2 JPEG pixels are never re-encoded. The Gallery mirror therefore has to
 * describe the display transform through EXIF tags:</p>
 * <ul>
 *   <li>capture time is written as local wall clock plus an explicit UTC offset;</li>
 *   <li>orientation is derived from Camera2 SENSOR_ORIENTATION, lens facing, display
 *       rotation and any scaler rotation already baked into the JPEG pixels.</li>
 * </ul>
 */
final class CameraExifMetadata {
    static final int LENS_FACING_FRONT = 0;
    static final int LENS_FACING_BACK = 1;
    static final int LENS_FACING_UNKNOWN = -1;

    private CameraExifMetadata() {}

    static int normalizeRotation(int degrees) {
        int r = degrees % 360;
        return r < 0 ? r + 360 : r;
    }

    /**
     * Converts an Image timestamp (elapsed-time nanoseconds) into wall-clock capture time.
     * Falls back to the observed wall clock if the timestamp is missing or implausible.
     */
    static long captureTimeMillis(long timestampNs, long nowElapsedNanos, long nowWallMillis) {
        if (timestampNs <= 0 || nowElapsedNanos <= 0 || nowWallMillis <= 0) return nowWallMillis;
        long ageNanos = nowElapsedNanos - timestampNs;
        if (ageNanos < 0 || ageNanos > 5L * 60L * 1000000000L) return nowWallMillis;
        return nowWallMillis - ageNanos / 1000000L;
    }

    static String localTimestamp(long millis, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US);
        f.setTimeZone(tz == null ? TimeZone.getDefault() : tz);
        return f.format(new Date(millis));
    }

    /** RFC 3339 numeric offset such as +08:00, -05:00 or +00:00. */
    static String offsetString(long millis, TimeZone tz) {
        TimeZone zone = tz == null ? TimeZone.getDefault() : tz;
        int offsetMillis = zone.getOffset(millis);
        char sign = offsetMillis < 0 ? '-' : '+';
        int totalMinutes = Math.abs(offsetMillis) / 60000;
        int hours = totalMinutes / 60;
        int minutes = totalMinutes % 60;
        return String.format(Locale.US, "%c%02d:%02d", sign, hours, minutes);
    }

    static int orientationFromRotation(int rotationDegrees, boolean mirrored) {
        int rot = normalizeRotation(rotationDegrees);
        if (!mirrored) {
            switch (rot) {
                case 90: return ExifInterface.ORIENTATION_ROTATE_90;      // 6
                case 180: return ExifInterface.ORIENTATION_ROTATE_180;    // 3
                case 270: return ExifInterface.ORIENTATION_ROTATE_270;    // 8
                default: return ExifInterface.ORIENTATION_NORMAL;         // 1
            }
        }
        // Front-facing output is mirrored before rotation. EXIF values 2/7/4/5 encode
        // "mirror horizontal and rotate 0/90/180/270 degrees clockwise".
        switch (rot) {
            case 90: return ExifInterface.ORIENTATION_TRANSVERSE;         // 7
            case 180: return ExifInterface.ORIENTATION_FLIP_VERTICAL;     // 4
            case 270: return ExifInterface.ORIENTATION_TRANSPOSE;         // 5
            default: return ExifInterface.ORIENTATION_FLIP_HORIZONTAL;    // 2
        }
    }

    /**
     * Camera2 standard orientation: back = sensor - display rotation; front =
     * sensor + display rotation, and the front result is mirrored horizontally.
     * {@code pixelRotationDegrees} is already baked into the JPEG pixels (for example a
     * HAL SCALER_ROTATE_AND_CROP rotation), so it is removed from the required EXIF tag.
     */
    static int orientationForCapture(int originalOrientation, int sensorOrientation,
                                     int lensFacing, int deviceRotationDegrees,
                                     int pixelRotationDegrees) {
        if (originalOrientation >= ExifInterface.ORIENTATION_FLIP_HORIZONTAL
                && originalOrientation <= ExifInterface.ORIENTATION_ROTATE_270) {
            // A valid non-normal tag already describes the JPEG display transform.
            return originalOrientation;
        }
        boolean front = lensFacing == LENS_FACING_FRONT;
        int device = normalizeRotation(deviceRotationDegrees);
        int sensor = normalizeRotation(sensorOrientation);
        int rotation = front ? (sensor + device) % 360 : (sensor - device + 360) % 360;
        rotation = normalizeRotation(rotation - normalizeRotation(pixelRotationDegrees));
        return orientationFromRotation(rotation, front);
    }

    static boolean swapsDimensions(int orientation) {
        switch (orientation) {
            case ExifInterface.ORIENTATION_TRANSPOSE:      // 5
            case ExifInterface.ORIENTATION_ROTATE_90:      // 6
            case ExifInterface.ORIENTATION_TRANSVERSE:     // 7
            case ExifInterface.ORIENTATION_ROTATE_270:     // 8
                return true;
            default:
                return false;
        }
    }

    static int[] displayedSize(int rawWidth, int rawHeight, int orientation) {
        return swapsDimensions(orientation)
                ? new int[]{rawHeight, rawWidth}
                : new int[]{rawWidth, rawHeight};
    }
}