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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Camera socket mode 8 (AVC, camera recordings). One NV12 frame in, one access unit out,
 * all integers big-endian. Based on tiann/iDroid VideoEncoderLink at 4ea48d7c, with the
 * AirPlay/display HEVC (mode 9) branch deliberately left out of this camera port.
 *
 * <p>R117-CAMERA-10.11: the MediaCodec name is cached immediately after creation and the
 * codec has exactly one owner ({@link #release()}). A RELEASED codec is never queried again.
 * Input EOF queues a codec EOS and drains every pending output before release.</p>
 */
final class VideoEncoderLink {
    private static final String TAG = "iDroidEncoder";
    private static final int NV12 = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
    private static final long EOS_MARK = Long.MIN_VALUE;
    private static final long EOS_DRAIN_TIMEOUT_NS = 2_000_000_000L;

    enum State { NEW, CONFIGURED, STARTED, STOPPING, EOS_RECEIVED, RELEASED, FAILED }

    private final MediaCodec codec;
    private final String codecName;
    private final Object stateLock = new Object();
    private final Object releaseLock = new Object();
    private State state = State.NEW;
    private boolean released;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final int width, height, stride, slice;
    private final byte[] pixels;
    private byte[] encoded = new byte[65536];
    private final LinkedBlockingQueue<Long> queued = new LinkedBlockingQueue<>();
    private final int rate;
    private volatile Throwable writerFailure;
    private volatile boolean eosDrained;

    static void serve(LocalSocket socket) throws IOException {
        if (Build.VERSION.SDK_INT < 29) return;
        DataInputStream in = new DataInputStream(new LocalSocketInput(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        int w;
        try { w = in.readInt(); }
        catch (EOFException e) { return; }  // a session that had no frame
        int h;
        try { h = in.readInt(); }
        catch (EOFException e) { return; }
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
        String codecName = null;
        // Prefer an encoder that accepts the requested bitrate as-is; then retry
        // candidates whose advertised bitrate range requires clamping (upstream AVC
        // negotiation). Mode 9 HEVC stays isolated from this camera path.
        for (boolean allowClamp : new boolean[] {false, true}) {
            if (codec != null) break;
            for (MediaCodecInfo entry : infos) {
                MediaCodec candidate = null;
                String candidateName = null;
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
                    candidate = MediaCodec.createByCodecName(entry.getName());
                    // Cache the name immediately: once released, getName() throws
                    // IllegalStateException: codec is released already.
                    candidateName = candidate.getName();
                    candidate.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    candidate.start();
                    codec = candidate;
                    codecName = candidateName;
                    candidate = null;
                    Log.i(TAG, "camera-avc negotiate codec=" + codecName + " mime=" + mime
                            + " size=" + w + "x" + h + " rate=" + rate + " bitrate=" + candidateBits
                            + " clamped=" + (candidateBits != bits));
                    if (candidateBits != bits)
                        Log.i(TAG, "AVC bitrate clamped " + bits + " -> " + candidateBits);
                    break;
                } catch (IOException | RuntimeException e) {
                    Log.w(TAG, "Hardware " + entry.getName() + " unavailable", e);
                    if (candidate != null) releaseOnce(candidate, candidateName);
                }
            }
        }
        if (codec == null) {
            Log.w(TAG, "camera-avc negotiate failed mime=" + mime + " size=" + w + "x" + h);
            return;
        }
        int frames = 0;
        VideoEncoderLink link = null;
        try {
            link = new VideoEncoderLink(codec, codecName, w, h, rate);
            frames = link.record(socket, in, out);
        } catch (IOException e) {
            // Mid-session input/output failure: contained here with full stack; the
            // codec is still released exactly once below. Pre-session socket setup
            // failures (before this try) propagate to CameraLink's Peer isolation.
            Log.w(TAG, "camera-avc io failed codec=" + codecName, e);
        } catch (RuntimeException e) {
            Log.w(TAG, "camera-avc failed codec=" + codecName, e);
        } finally {
            if (link != null) {
                // record() has already joined the writer, so no thread touches codec now.
                link.release();
            } else {
                releaseOnce(codec, codecName);
            }
            // Log using the cached name only. Never call codec.getName() here.
            Log.i(TAG, "camera-avc release codec=" + codecName + " frames=" + frames
                    + " released=" + (link == null || link.isReleased()));
        }
    }

    private static void releaseOnce(MediaCodec codec, String cachedName) {
        if (codec == null) return;
        try {
            codec.release();
        } catch (RuntimeException e) {
            Log.w(TAG, "camera-avc release failed codec=" + cachedName, e);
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

    /** Package-private for the offline lifecycle tests; production creates this via serve(). */
    VideoEncoderLink(MediaCodec codec, String codecName, int w, int h, int rate) throws IOException {
        this.codec = codec;
        this.codecName = codecName;
        this.rate = rate;
        transition(State.NEW, State.CONFIGURED);
        width = w;
        height = h;
        MediaFormat layout = codec.getInputFormat();
        stride = layout.getInteger(MediaFormat.KEY_STRIDE, width);
        int rows = layout.getInteger(MediaFormat.KEY_SLICE_HEIGHT, height);
        slice = rows == 0 ? height : rows;
        if (stride < width || slice < height) {
            markFailed();
            throw new IOException("Invalid NV12 layout");
        }
        pixels = new byte[w * h * 3 / 2];
        transition(State.CONFIGURED, State.STARTED);
    }

    State state() {
        synchronized (stateLock) { return state; }
    }

    boolean isReleased() {
        synchronized (releaseLock) { return released; }
    }

    private void transition(State from, State to) {
        synchronized (stateLock) {
            if (state == from) state = to;
            else if (state != State.RELEASED && state != State.FAILED) state = to;
        }
    }

    void requestStop() {
        synchronized (stateLock) {
            if (state != State.RELEASED && state != State.FAILED) state = State.STOPPING;
        }
    }

    private void markFailed() {
        synchronized (stateLock) {
            if (state != State.RELEASED) state = State.FAILED;
        }
    }

    /**
     * Single codec owner. Safe to call repeatedly and from several threads: MediaCodec.release()
     * runs at most once and the name is never queried here.
     */
    void release() {
        synchronized (releaseLock) {
            if (released) return;
            released = true;
            synchronized (stateLock) { state = State.RELEASED; }
            releaseOnce(codec, codecName);
        }
    }

    private int record(LocalSocket socket, DataInputStream in, DataOutputStream out) throws IOException {
        // Admit only a codec that actually returns a frame without looking ahead.
        // The guest can still select its software encoder until it receives SPS/PPS.
        Arrays.fill(pixels, 0, width * height, (byte) 16);
        Arrays.fill(pixels, width * height, pixels.length, (byte) 128);
        try {
            submit(0, 0);
            receive(0, false);
        } catch (IOException | RuntimeException e) {
            markFailed();
            throw e;
        }
        MediaFormat output = codec.getOutputFormat();
        byte[][] sets = encoderParameterSets(output.getByteBuffer("csd-0"), output.getByteBuffer("csd-1"));
        for (byte[] set : sets) out.writeInt(set.length);
        for (byte[] set : sets) out.write(set);
        Log.i(TAG, "camera-avc parameter-sets codec=" + codecName + " count=" + sets.length
                + (sets.length > 0 ? " sps=" + sets[0].length : "")
                + (sets.length > 1 ? " pps=" + sets[1].length : ""));
        socket.setSoTimeout(0);
        Log.i(TAG, codecName + " ready " + width + "x" + height);
        // Let the next input reach MediaCodec while the previous frame is encoding.
        Thread writer = new Thread(() -> drain(socket, out), "video-encoder");
        writer.start();
        int frames = 0;
        boolean inputEnded = false;
        try {
            int request;
            while ((request = in.read()) >= 0) {
                Bundle change = new Bundle();
                if (frames == 0 || request != 0) change.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                if (!change.isEmpty()) codec.setParameters(change);
                in.readFully(pixels);
                long pts = ++frames * 1000000L / rate;
                submit(pts, 0);
                queued.add(pts);
            }
            inputEnded = true;
            Log.i(TAG, "camera-avc input-eos frames=" + frames);
        } catch (IOException | RuntimeException e) {
            markFailed();
            Log.w(TAG, "camera-avc input failed codec=" + codecName + " frames=" + frames, e);
            throw e;
        } finally {
            // Queue codec EOS after every accepted input, then let the writer drain all
            // pending output (including the EOS buffer) before this thread returns.
            if (inputEnded) {
                transition(State.STARTED, State.EOS_RECEIVED);
                long eosPts = (frames + 1L) * 1000000L / rate;
                try { submit(eosPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); }
                catch (IOException | RuntimeException e) {
                    markFailed();
                    Log.w(TAG, "camera-avc eos queue failed codec=" + codecName, e);
                }
            }
            requestStop();
            queued.add(EOS_MARK);
            try {
                writer.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                markFailed();
            }
            if (writerFailure != null) markFailed();
            else if (eosDrained && state() == State.STOPPING) {
                // STOPPING is the terminal pre-release state; release() sets RELEASED.
            }
        }
        return frames;
    }

    private void drain(LocalSocket socket, DataOutputStream out) {
        int frames = 0;
        try {
            while (true) {
                Long next = queued.take();
                if (next == EOS_MARK) {
                    eosDrained = drainEos(out);
                    break;
                }
                long pts = next;
                receive(pts, true);
                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                if (frames == 0 && !key) throw new IOException("The stream needs an IDR");
                frames++;
                if (key && (frames == 1 || frames % 30 == 0)) {
                    Log.i(TAG, "camera-avc keyframe codec=" + codecName + " frame=" + frames + " bytes=" + info.size
                            + " ptsUs=" + info.presentationTimeUs);
                }
                out.writeInt(key ? info.size : -info.size);
                out.write(encoded, 0, info.size);
                if (frames % 30 == 0) {
                    Log.i(TAG, "camera-avc output codec=" + codecName + " frame=" + frames + " key=" + key
                            + " bytes=" + info.size + " ptsUs=" + info.presentationTimeUs);
                }
            }
        } catch (InterruptedException done) {
            Thread.currentThread().interrupt();
            writerFailure = done;
        } catch (IOException | RuntimeException e) {
            writerFailure = e;
            Log.w(TAG, "camera-avc output failed codec=" + codecName + " frames=" + frames, e);
            try { socket.shutdownInput(); } catch (IOException ignored) {}
        } finally {
            // No codec.getName() here: the codec may already be releasing in another path.
            Log.i(TAG, "camera-avc encoded codec=" + codecName + " frames=" + frames
                    + " eos_drained=" + eosDrained);
        }
    }

    /** Drain remaining codec output up to and including the EOS output buffer. */
    private boolean drainEos(DataOutputStream out) {
        long deadline = System.nanoTime() + EOS_DRAIN_TIMEOUT_NS;
        int extra = 0;
        while (System.nanoTime() < deadline) {
            int index;
            try {
                index = codec.dequeueOutputBuffer(info, 50_000);
            } catch (RuntimeException e) {
                Log.w(TAG, "camera-avc eos dequeue failed codec=" + codecName, e);
                return false;
            }
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) continue;
            if (index < 0) continue;
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            try {
                if (!eos && !config && info.size > 0) {
                    // Never discard a trailing encoded access unit while stopping.
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    if (info.size > encoded.length) encoded = new byte[info.size];
                    codec.getOutputBuffer(index).get(encoded, 0, info.size);
                    try {
                        out.writeInt(key ? info.size : -info.size);
                        out.write(encoded, 0, info.size);
                    } catch (IOException e) {
                        Log.w(TAG, "camera-avc eos tail write failed codec=" + codecName, e);
                    }
                    extra++;
                }
            } finally {
                try { codec.releaseOutputBuffer(index, false); }
                catch (RuntimeException e) { Log.w(TAG, "camera-avc eos release-output failed codec=" + codecName, e); }
            }
            if (eos) {
                Log.i(TAG, "camera-avc eos-drained codec=" + codecName + " extra=" + extra);
                return true;
            }
        }
        Log.w(TAG, "camera-avc eos-drain timeout codec=" + codecName);
        return false;
    }

    private void submit(long pts, int flags) throws IOException {
        int index = codec.dequeueInputBuffer(500000);
        if (index < 0) throw new IOException("Input stalled");
        if (flags == 0) {
            ByteBuffer buffer = codec.getInputBuffer(index);
            if (buffer == null) throw new IOException("No input buffer");
            if (stride == width && slice == height) {
                buffer.put(pixels);
            } else {
                for (int y = 0; y < height * 3 / 2; y++) {
                    buffer.position((y < height ? y : slice + y - height) * stride);
                    buffer.put(pixels, y * width, width);
                }
            }
            codec.queueInputBuffer(index, 0, buffer.position(), pts, flags);
        } else {
            codec.queueInputBuffer(index, 0, 0, pts, flags);
        }
    }

    private void receive(long pts, boolean requireKeyCheck) throws IOException {
        for (;;) {
            int index = codec.dequeueOutputBuffer(info, 500000);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) throw new IOException("Output stalled");
            if (index < 0) continue;
            try {
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) continue;
                if (info.size <= 0 || info.presentationTimeUs != pts) throw new IOException("Delayed output");
                if (info.size > encoded.length) encoded = new byte[info.size];
                ByteBuffer out = codec.getOutputBuffer(index);
                if (out == null) throw new IOException("No output buffer");
                out.get(encoded, 0, info.size);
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