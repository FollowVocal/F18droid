// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.media.ExifInterface;
import android.provider.MediaStore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Shared HOST MOCK helpers for R117-CAMERA-10.12 gallery metadata tests. */
final class MediaStoreTestSupport {
    private MediaStoreTestSupport() {}

    static Context context(final ContentResolver resolver) {
        return new Context() {
            @Override public <T> T getSystemService(Class<T> c) { return null; }
            @Override public Resources getResources() { return null; }
            @Override public int checkSelfPermission(String p) { return 0; }
            @Override public void requestPermissions(String[] p, int r) {}
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
    }

    static ExifInterface exif(byte[] jpeg) throws IOException {
        return new ExifInterface(new ByteArrayInputStream(jpeg));
    }

    /** Minimal JPEG with SOF0 4096x3072 plus a synthetic EXIF trailer understood by stubs. */
    static byte[] cameraJpeg(int width, int height, String extraExif) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF); out.write(0xD8);
        // SOF0: length=17, precision=8, H, W, 3 components (marker walk only reads H/W).
        out.write(0xFF); out.write(0xC0);
        out.write(0x00); out.write(0x11);
        out.write(0x08);
        out.write((height >> 8) & 0xFF); out.write(height & 0xFF);
        out.write((width >> 8) & 0xFF); out.write(width & 0xFF);
        out.write(0x03);
        for (int i = 0; i < 9; i++) out.write(0x11);
        if (extraExif != null) out.write(extraExif.getBytes(StandardCharsets.ISO_8859_1), 0,
                extraExif.getBytes(StandardCharsets.ISO_8859_1).length);
        out.write(0xFF); out.write(0xD9);
        return out.toByteArray();
    }

    static CameraGallery.CaptureMetadata mainPortrait(long captureMillis) {
        return new CameraGallery.CaptureMetadata(captureMillis, 90,
                CameraExifMetadata.LENS_FACING_BACK, 0, 0);
    }

    static CameraGallery.CaptureMetadata mainLandscape(long captureMillis) {
        return new CameraGallery.CaptureMetadata(captureMillis, 90,
                CameraExifMetadata.LENS_FACING_BACK, 90, 0);
    }

    static CameraGallery.Result mirrorWithSink(byte[] jpeg, long timestampNs,
                                               CameraGallery.Sink sink, CameraGallery.Dedup dedup,
                                               CameraGallery.CaptureMetadata meta) {
        return CameraGallery.mirrorJpeg(jpeg, timestampNs, true, sink, dedup,
                System.currentTimeMillis(), null, meta);
    }

    static CameraGallery.Result mirrorWithResolver(byte[] jpeg, long timestampNs,
                                                   MediaStoreTestResolver resolver,
                                                   CameraGallery.Dedup dedup,
                                                   CameraGallery.CaptureMetadata meta) {
        android.os.Build.VERSION.SDK_INT = 36;
        CameraGallery.MediaStoreSink sink = new CameraGallery.MediaStoreSink(
                context(resolver), resolver::scan);
        return mirrorWithSink(jpeg, timestampNs, sink, dedup, meta);
    }
}