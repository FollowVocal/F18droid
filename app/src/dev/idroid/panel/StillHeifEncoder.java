// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Encodes a single NV12 still into a HEIC file using Android's HEIF image encoder
 * (c2.mtk.heif.encoder on the supported MediaTek devices) and MediaMuxer's HEIF muxer.
 * The guest's ImageIO/CMPhoto encoder path is not available in this environment; this
 * class is the host-side backend that can be wired to guest still capture requests.
 */
final class StillHeifEncoder {
    private static final String TAG = "iDroidHeif";
    private static final String MIME_HEIC = "image/vnd.android.heic";

    static final class Result {
        final boolean ok;
        final long bytes;
        final String error;

        Result(boolean ok, long bytes, String error) {
            this.ok = ok;
            this.bytes = bytes;
            this.error = error;
        }
    }

    private StillHeifEncoder() {}

    private static volatile Boolean supported;

    /** Whether this device exposes an Android HEIF still encoder (image/vnd.android.heic). */
    static boolean isAvailable() {
        Boolean s = supported;
        if (s != null) return s;
        boolean found = false;
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (!info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (MIME_HEIC.equalsIgnoreCase(type)) {
                        found = true;
                        break;
                    }
                }
                if (found) break;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "HEIF encoder probe failed", e);
        }
        supported = found;
        return found;
    }

    static Result encodeNv12(byte[] nv12, int width, int height, int quality, File out) {
        return encodeNv12(nv12, 0, width, height, quality, out);
    }

    /**
     * @param nv12 planar NV12 bytes (Y followed by interleaved UV), with at least w*h*3/2 bytes at offset
     */
    static Result encodeNv12(byte[] nv12, int offset, int width, int height, int quality, File out) {
        if (nv12 == null || offset < 0 || width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0
                || nv12.length - offset < width * height * 3 / 2) {
            return new Result(false, 0, "invalid NV12 input");
        }
        if (out == null) return new Result(false, 0, "null output");
        //noinspection ResultOfMethodCallIgnored
        out.delete();
        MediaCodec enc = null;
        MediaMuxer muxer = null;
        boolean muxStarted = false;
        boolean encStarted = false;
        try {
            MediaFormat format = new MediaFormat();
            format.setString(MediaFormat.KEY_MIME, MIME_HEIC);
            format.setInteger(MediaFormat.KEY_WIDTH, width);
            format.setInteger(MediaFormat.KEY_HEIGHT, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            format.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2_000_000, width * height / 2));
            if (quality > 0) format.setInteger(MediaFormat.KEY_QUALITY, Math.min(100, quality));
            enc = MediaCodec.createEncoderByType(MIME_HEIC);
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            encStarted = true;
            muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputQueued = false, eosQueued = false, eos = false;
            int track = -1, samples = 0;
            long deadline = System.currentTimeMillis() + 30_000L;
            while (!eos && System.currentTimeMillis() < deadline) {
                if (!inputQueued) {
                    int index = enc.dequeueInputBuffer(10_000);
                    if (index >= 0) {
                        Image image = enc.getInputImage(index);
                        if (image == null) {
                            enc.queueInputBuffer(index, 0, 0, 0, 0);
                        } else {
                            try {
                                fillNv12(image, nv12, offset, width, height);
                            } finally {
                                image.close();
                            }
                            enc.queueInputBuffer(index, 0, width * height * 3 / 2, 0, 0);
                        }
                        inputQueued = true;
                    }
                } else if (!eosQueued && samples > 0) {
                    int index = enc.dequeueInputBuffer(10_000);
                    if (index >= 0) {
                        enc.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        eosQueued = true;
                    }
                }
                int index = enc.dequeueOutputBuffer(info, 10_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxStarted) {
                        track = muxer.addTrack(enc.getOutputFormat());
                        muxer.start();
                        muxStarted = true;
                    }
                } else if (index >= 0) {
                    ByteBuffer buffer = enc.getOutputBuffer(index);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                    if (info.size > 0 && buffer != null) {
                        if (!muxStarted) {
                            track = muxer.addTrack(enc.getOutputFormat());
                            muxer.start();
                            muxStarted = true;
                        }
                        muxer.writeSampleData(track, buffer, info);
                        samples++;
                    }
                    enc.releaseOutputBuffer(index, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos = true;
                }
            }
            try { enc.stop(); } catch (RuntimeException ignored) {}
            enc.release();
            enc = null;
            encStarted = false;
            if (muxStarted) {
                muxer.stop();
                muxer.release();
                muxer = null;
                muxStarted = false;
            }
            long bytes = out.length();
            boolean ok = eos && samples > 0 && bytes > 0;
            if (!ok) Log.w(TAG, "HEIC encode incomplete eos=" + eos + " samples=" + samples + " bytes=" + bytes);
            return new Result(ok, bytes, ok ? null : "HEIC encode incomplete: eos=" + eos + " samples=" + samples);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "HEIC encode failed", e);
            return new Result(false, out.length(), e.toString());
        } finally {
            if (enc != null) {
                if (encStarted) try { enc.stop(); } catch (RuntimeException ignored) {}
                try { enc.release(); } catch (RuntimeException ignored) {}
            }
            if (muxer != null) {
                if (muxStarted) try { muxer.stop(); } catch (RuntimeException ignored) {}
                try { muxer.release(); } catch (RuntimeException ignored) {}
            }
        }
    }

    /**
     * Rotates the NV12 payload at {@code offset} clockwise by 90, 180 or 270 degrees.
     * Returns null for 0 degrees. Output has swapped dimensions for 90/270.
     */
    static byte[] rotateNv12(byte[] src, int offset, int width, int height, int degrees) {
        int deg = ((degrees % 360) + 360) % 360;
        if (deg == 0) return null;
        if (deg != 90 && deg != 180 && deg != 270) return null;
        boolean swap = deg == 90 || deg == 270;
        int dstW = swap ? height : width, dstH = swap ? width : height;
        int srcY = offset, srcUV = offset + width * height;
        int dstUV = dstW * dstH;
        byte[] dst = new byte[width * height * 3 / 2];
        if (deg == 90) {
            for (int y = 0; y < height; y++) {
                int srcRow = srcY + y * width;
                for (int x = 0; x < width; x++)
                    dst[x * dstW + (height - 1 - y)] = src[srcRow + x];
            }
            int cw = width / 2, ch = height / 2;
            for (int cy = 0; cy < ch; cy++) {
                int srcRow = srcUV + cy * width;
                for (int cx = 0; cx < cw; cx++) {
                    int dstIdx = dstUV + (cx * ch + (ch - 1 - cy)) * 2;
                    dst[dstIdx] = src[srcRow + cx * 2];
                    dst[dstIdx + 1] = src[srcRow + cx * 2 + 1];
                }
            }
        } else if (deg == 180) {
            for (int y = 0; y < height; y++) {
                int srcRow = srcY + y * width;
                int dstRow = (height - 1 - y) * width;
                for (int x = 0; x < width; x++)
                    dst[dstRow + (width - 1 - x)] = src[srcRow + x];
            }
            int cw = width / 2, ch = height / 2;
            for (int cy = 0; cy < ch; cy++) {
                int srcRow = srcUV + cy * width;
                for (int cx = 0; cx < cw; cx++) {
                    int dstIdx = dstUV + ((ch - 1 - cy) * cw + (cw - 1 - cx)) * 2;
                    dst[dstIdx] = src[srcRow + cx * 2];
                    dst[dstIdx + 1] = src[srcRow + cx * 2 + 1];
                }
            }
        } else { // 270 clockwise
            for (int y = 0; y < height; y++) {
                int srcRow = srcY + y * width;
                for (int x = 0; x < width; x++)
                    dst[(width - 1 - x) * dstW + y] = src[srcRow + x];
            }
            int cw = width / 2, ch = height / 2;
            for (int cy = 0; cy < ch; cy++) {
                int srcRow = srcUV + cy * width;
                for (int cx = 0; cx < cw; cx++) {
                    int dstIdx = dstUV + (((cw - 1 - cx) * ch) + cy) * 2;
                    dst[dstIdx] = src[srcRow + cx * 2];
                    dst[dstIdx + 1] = src[srcRow + cx * 2 + 1];
                }
            }
        }
        return dst;
    }

    private static void fillNv12(Image image, byte[] nv12, int offset, int width, int height) {
        Image.Plane[] planes = image.getPlanes();
        int yBase = offset;
        int uvBase = offset + width * height;
        Image.Plane yPlane = planes[0];
        ByteBuffer yBuf = yPlane.getBuffer();
        int yRow = yPlane.getRowStride(), yPixel = yPlane.getPixelStride();
        if (yPixel == 1) {
            for (int y = 0; y < height; y++) {
                yBuf.position(y * yRow);
                yBuf.put(nv12, yBase + y * width, width);
            }
        } else {
            for (int y = 0; y < height; y++)
                for (int x = 0; x < width; x++)
                    yBuf.put(y * yRow + x * yPixel, nv12[yBase + y * width + x]);
        }
        Image.Plane uPlane = planes[1], vPlane = planes[2];
        ByteBuffer uBuf = uPlane.getBuffer(), vBuf = vPlane.getBuffer();
        int uRow = uPlane.getRowStride(), uPixel = uPlane.getPixelStride();
        int vRow = vPlane.getRowStride(), vPixel = vPlane.getPixelStride();
        int cw = width / 2, ch = height / 2;
        for (int y = 0; y < ch; y++) {
            int src = uvBase + y * width;
            for (int x = 0; x < cw; x++) {
                uBuf.put(y * uRow + x * uPixel, nv12[src + 2 * x]);
                vBuf.put(y * vRow + x * vPixel, nv12[src + 2 * x + 1]);
            }
        }
    }
}