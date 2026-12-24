// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class JPEGDecodeTest {
    public static void main(String[] args) {
        byte[] jpeg = GalleryTestSupport.jpeg(4096, 17);
        if (!CameraGallery.isValidJpeg(jpeg)) throw new AssertionError("valid JPEG rejected");
        if (CameraGallery.isValidJpeg(new byte[]{0, 1, 2, 3})) throw new AssertionError("invalid JPEG accepted");
        BitmapFactory.nextBitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888);
        byte[] frame = CameraJpeg.decodeToNv12Frame(jpeg, 8, 4, 0, 123456789L);
        if (frame == null || frame.length != 1 + 8 + 8 * 4 * 3 / 2)
            throw new AssertionError("decoded frame size wrong");
        if (ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).getLong(1) != 123456789L)
            throw new AssertionError("timestamp not preserved");
        if (frame[0] != 1) throw new AssertionError("still tag must be 1");
        // EXIF rotation path still emits a valid rotated wire frame.
        BitmapFactory.nextBitmap = Bitmap.createBitmap(4, 8, Bitmap.Config.ARGB_8888);
        byte[] rotated = CameraJpeg.decodeToNv12Frame(jpeg, 8, 4, 90, 9L);
        if (rotated == null || rotated.length != frame.length)
            throw new AssertionError("rotation decode failed");
        System.out.println("JPEGDecodeTest: PASS");
    }
}
