// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.Semaphore;

/**
 * Camera socket mode 8 (AVC, camera recordings). One NV12 frame in, one access unit out,
 * all integers big-endian. Based on tiann/iDroid VideoEncoderLink at 4ea48d7c, with the
 * AirPlay/display HEVC (mode 9) branch deliberately left out of this camera port.
 */
final class VideoEncoderLink {
    private static final String TAG = "iDroidEncoder";
    private static final int NV12 = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
    private final MediaCodec codec;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final int width, height, stride, slice;
    private final byte[] pixels;
    private byte[] encoded = new byte[65536];
    private final Semaphore queued = new Semaphore(0);
    private final int rate;

    static void serve(LocalSocket socket) throws IOException {
        if (Build.VERSION.SDK_INT < 29) return;
        DataInputStream in = new DataInputStream(new LocalSocketInput(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        int w;
        try { w = in.readInt(); }
        catch (EOFException e) { return; }  // a session that had no frame
        int h = in.readInt();
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || ((w | h) & 1) != 0) return;
        int rate = 30, bits = w * h * 9;
        if (bits <= 0) return;
        String mime = MediaFormat.MIMETYPE_VIDEO_AVC;
        MediaCodecInfo[] infos;
        try {
            infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        } catch (RuntimeException e) {
            Log.w(TAG, "Hardware " + mime + " unavailable", e);
            return;
        }
        MediaCodec codec = null;
        // Prefer an encoder that accepts the requested bitrate as-is; then retry
        // candidates whose advertised bitrate range requires clamping (upstream AVC
        // negotiation). Mode 9 HEVC stays isolated from this camera path.
        for (boolean allowClamp : new boolean[] {false, true}) {
            if (codec != null) break;
            for (MediaCodecInfo entry : infos) {
                try {
                    if (!isHardware(entry, mime)) continue;
                    MediaCodecInfo.CodecCapabilities caps = entry.getCapabilitiesForType(mime);
                    MediaCodecInfo.VideoCapabilities video = caps.getVideoCapabilities();
                    int cMin = 0, cMax = 0;
                    if (video != null) {
                        android.util.Range<Integer> range = video.getBitrateRange();
                        if (range != null) {
                            cMin = range.getLower();
                            cMax = range.getUpper();
                        }
                    }
                    int candidateBits = clampBitrate(bits, cMin, cMax);
                    if (!allowClamp && candidateBits != bits) continue;
                    if (allowClamp && candidateBits == bits) continue;
                    MediaFormat format = makeFormat(mime, w, h, rate, candidateBits);
                    if (!caps.isFormatSupported(format)) continue;
                    codec = MediaCodec.createByCodecName(entry.getName());
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    codec.start();
                    Log.i(TAG, "camera-avc negotiate codec=" + entry.getName() + " mime=" + mime
                            + " size=" + w + "x" + h + " rate=" + rate + " bitrate=" + candidateBits
                            + " clamped=" + (candidateBits != bits));
                    if (candidateBits != bits)
                        Log.i(TAG, "AVC bitrate clamped " + bits + " -> " + candidateBits);
                    break;
                } catch (IOException | RuntimeException e) {
                    Log.w(TAG, "Hardware " + entry.getName() + " unavailable", e);
                    if (codec != null) {
                        codec.release();
                        codec = null;
                    }
                }
            }
        }
        if (codec == null) {
            Log.w(TAG, "camera-avc negotiate failed mime=" + mime + " size=" + w + "x" + h);
            return;
        }
        int frames = 0;
        try {
            frames = new VideoEncoderLink(codec, w, h, rate).record(socket, in, out);
        } catch (RuntimeException e) {
            Log.w(TAG, "Hardware AVC failed", e);
        } finally {
            codec.release();
            Log.i(TAG, "camera-avc release codec=" + codec.getName() + " frames=" + frames);
        }
    }

    private static MediaFormat makeFormat(String mime, int w, int h, int rate, int bits) {
        MediaFormat format = MediaFormat.createVideoFormat(mime, w, h);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, NV12);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, rate);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bits);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        format.setInteger(MediaFormat.KEY_LATENCY, 0);
        format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC);
        format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        return format;
    }

    static int clampBitrate(int requested, int min, int max) {
        if (max <= 0 || min > max) return requested;
        if (requested < min) return min;
        if (requested > max) return max;
        return requested;
    }

    private static boolean isHardware(MediaCodecInfo entry, String mime) {
        if (!entry.isEncoder() || entry.isAlias() || !entry.isHardwareAccelerated() || entry.isSoftwareOnly()
                || !Arrays.asList(entry.getSupportedTypes()).contains(mime))
            return false;
        int[] formats = entry.getCapabilitiesForType(mime).colorFormats;
        return Arrays.stream(formats).anyMatch(c -> c == NV12);
    }

    private VideoEncoderLink(MediaCodec codec, int w, int h, int rate) throws IOException {
        this.codec = codec;
        this.rate = rate;
        width = w;
        height = h;
        MediaFormat layout = codec.getInputFormat();
        stride = layout.getInteger(MediaFormat.KEY_STRIDE, width);
        int rows = layout.getInteger(MediaFormat.KEY_SLICE_HEIGHT, height);
        slice = rows == 0 ? height : rows;
        if (stride < width || slice < height) throw new IOException("Invalid NV12 layout");
        pixels = new byte[w * h * 3 / 2];
    }

    private int record(LocalSocket socket, DataInputStream in, DataOutputStream out) throws IOException {
        // Admit only a codec that actually returns a frame without looking ahead.
        // The guest can still select its software encoder until it receives SPS/PPS.
        Arrays.fill(pixels, 0, width * height, (byte) 16);
        Arrays.fill(pixels, width * height, pixels.length, (byte) 128);
        submit(0);
        receive(0);
        MediaFormat output = codec.getOutputFormat();
        byte[][] sets = encoderParameterSets(output.getByteBuffer("csd-0"), output.getByteBuffer("csd-1"));
        for (byte[] set : sets) out.writeInt(set.length);
        for (byte[] set : sets) out.write(set);
        Log.i(TAG, "camera-avc parameter-sets count=" + sets.length
                + (sets.length > 0 ? " sps=" + sets[0].length : "")
                + (sets.length > 1 ? " pps=" + sets[1].length : ""));
        socket.setSoTimeout(0);
        Log.i(TAG, codec.getName() + " ready " + width + "x" + height);
        // Let the next input reach MediaCodec while the previous frame is encoding.
        Thread writer = new Thread(() -> drain(socket, out), "video-encoder");
        writer.start();
        int frames = 0;
        try {
            int request;
            while ((request = in.read()) >= 0) {
                Bundle change = new Bundle();
                if (frames == 0 || request != 0) change.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                if (!change.isEmpty()) codec.setParameters(change);
                in.readFully(pixels);
                submit(++frames * 1000000L / rate);  // the codec shares its bits out by these
                queued.release();
            }
        } finally {
            // The guest waits for every reply before closing the stream.
            writer.interrupt();
            try { writer.join(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        Log.i(TAG, "camera-avc input-eos frames=" + frames);
        return frames;
    }

    private void drain(LocalSocket socket, DataOutputStream out) {
        int frames = 0;
        try {
            while (true) {
                queued.acquire();
                receive(++frames * 1000000L / rate);
                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                if (frames == 1 && !key) throw new IOException("The stream needs an IDR");
                if (key && (frames == 1 || frames % 30 == 0)) {
                    Log.i(TAG, "camera-avc keyframe frame=" + frames + " bytes=" + info.size
                            + " ptsUs=" + info.presentationTimeUs);
                }
                out.writeInt(key ? info.size : -info.size);
                out.write(encoded, 0, info.size);
                if (frames % 30 == 0) {
                    Log.i(TAG, "camera-avc output frame=" + frames + " key=" + key
                            + " bytes=" + info.size + " ptsUs=" + info.presentationTimeUs);
                }
            }
        } catch (InterruptedException done) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Output failed", e);
            try { socket.shutdownInput(); } catch (IOException ignored) {}
        } finally {
            Log.i(TAG, codec.getName() + " encoded " + frames + " frames");
        }
    }

    private void submit(long pts) throws IOException {
        int index = codec.dequeueInputBuffer(500000);
        if (index < 0) throw new IOException("Input stalled");
        ByteBuffer buffer = codec.getInputBuffer(index);
        if (stride == width && slice == height) {
            buffer.put(pixels);
        } else {
            for (int y = 0; y < height * 3 / 2; y++) {
                buffer.position((y < height ? y : slice + y - height) * stride);
                buffer.put(pixels, y * width, width);
            }
        }
        codec.queueInputBuffer(index, 0, buffer.position(), pts, 0);
    }

    private void receive(long pts) throws IOException {
        for (;;) {
            int index = codec.dequeueOutputBuffer(info, 500000);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) throw new IOException("Output stalled");
            if (index < 0) continue;
            try {
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) continue;
                if (info.size <= 0 || info.presentationTimeUs != pts) throw new IOException("Delayed output");
                if (info.size > encoded.length) encoded = new byte[info.size];
                codec.getOutputBuffer(index).get(encoded, 0, info.size);
                return;
            } finally {
                codec.releaseOutputBuffer(index, false);
            }
        }
    }

    // Same AVC csd-0/csd-1 parsing as upstream AvcProtocol.encoderParameterSets().
    private static byte[][] encoderParameterSets(ByteBuffer csd0, ByteBuffer csd1) throws IOException {
        if (csd0 == null) throw new IOException("Missing AVC configuration");
        ByteBuffer first = csd0.duplicate();
        ByteBuffer second = csd1 == null || !csd1.hasRemaining() ? first : csd1.duplicate();
        byte[] sps = readEncoderParameter(first, 7);
        byte[] pps = readEncoderParameter(second, 8);
        if (first.hasRemaining() || second.hasRemaining()) throw new IOException("Extra AVC parameter set");
        return new byte[][]{sps, pps};
    }

    // H.264 Annex B: start codes and trailing zero bytes are outside each NAL.
    private static byte[] readEncoderParameter(ByteBuffer data, int type) throws IOException {
        int pos = data.position(), end = data.limit();
        while (pos < end && data.get(pos) == 0) ++pos;
        if (pos - data.position() < 2 || pos == end || data.get(pos) != 1)
            throw new IOException("Expected Annex B parameter set");
        int start = ++pos, zeros = 0;
        while (pos < end) {
            byte b = data.get(pos);
            if (b == 1 && zeros >= 2) break;
            zeros = b == 0 ? zeros + 1 : 0;
            ++pos;
        }
        int size = pos - zeros - start;
        if (size < 2 || size > 65535) throw new IOException("Bad AVC parameter size");
        int header = data.get(start) & 255;
        if ((header & 0x9f) != type || (header & 0x60) == 0) throw new IOException("Unexpected AVC parameter set");
        byte[] result = new byte[size];
        data.position(start);
        data.get(result);
        if (pos == end) data.position(end);  // discard trailing padding at the end of the buffer
        return result;
    }
}
