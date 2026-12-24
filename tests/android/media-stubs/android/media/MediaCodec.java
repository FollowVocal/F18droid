package android.media;
import android.os.Bundle;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
public class MediaCodec {
    public static final int CONFIGURE_FLAG_ENCODE = 1;
    public static final int INFO_TRY_AGAIN_LATER = -1;
    public static final int BUFFER_FLAG_CODEC_CONFIG = 2;
    public static final int BUFFER_FLAG_KEY_FRAME = 1;
    public static final int BUFFER_FLAG_END_OF_STREAM = 4;
    public static final String PARAMETER_KEY_REQUEST_SYNC_FRAME = "request-sync";
    public static MediaCodec nextInstance;
    public static int releaseCount;
    public final String name;
    public MediaFormat format;
    public MediaFormat outputFormat;
    public boolean configured, started, released;
    public static boolean throwOnStart;
    public long queuedPts = -1;
    public long lastQueuedPts;
    public int outputCalls;
    private int outputFrames;
    private boolean syncRequested;
    public int getNameCalls;
    public boolean getNameAfterRelease;
    public boolean eosQueued;
    public int eosOutputReleased;
    public int outputBuffersReleased;
    public boolean throwOnDequeue;
    public boolean throwOnOutput;
    private final ArrayDeque<Long> pendingPts = new ArrayDeque<>();
    private final ArrayDeque<Integer> pendingFlags = new ArrayDeque<>();
    private boolean lastWasEos;
    private byte[] output = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
    public MediaCodec(String name) { this.name = name; }
    public static MediaCodec createByCodecName(String name) throws java.io.IOException {
        nextInstance = new MediaCodec(name);
        return nextInstance;
    }
    public void configure(MediaFormat f, Object surface, Object crypto, int flags) {
        format = f;
        outputFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT));
        outputFormat.setInteger(MediaFormat.KEY_STRIDE, f.getInteger(MediaFormat.KEY_WIDTH));
        outputFormat.setInteger(MediaFormat.KEY_SLICE_HEIGHT, f.getInteger(MediaFormat.KEY_HEIGHT));
        outputFormat.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1f}));
        outputFormat.setByteBuffer("csd-1", ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x68, (byte) 0xce, 0x3c, (byte) 0x80}));
        configured = true;
    }
    public void start() { if (throwOnStart) throw new IllegalStateException("start failed"); started = true; }
    public void release() { released = true; releaseCount++; }
    public String getName() {
        getNameCalls++;
        if (released) {
            getNameAfterRelease = true;
            throw new IllegalStateException("codec is released already");
        }
        return name;
    }
    public MediaFormat getInputFormat() { return outputFormat != null ? outputFormat : format; }
    public void setParameters(Bundle b) {
        if (b != null && b.values.containsKey(PARAMETER_KEY_REQUEST_SYNC_FRAME)) syncRequested = true;
    }
    public int dequeueInputBuffer(long timeoutUs) { return 0; }
    public ByteBuffer getInputBuffer(int index) {
        int w = format.getInteger(MediaFormat.KEY_WIDTH, 16);
        int h = format.getInteger(MediaFormat.KEY_HEIGHT, 16);
        return ByteBuffer.allocate(w * h * 3);
    }
    public void queueInputBuffer(int index, int offset, int size, long pts, int flags) {
        lastQueuedPts = pts;
        queuedPts = pts;
        pendingPts.add(pts);
        pendingFlags.add(flags);
        if ((flags & BUFFER_FLAG_END_OF_STREAM) != 0) eosQueued = true;
    }
    public int dequeueOutputBuffer(BufferInfo info, long timeoutUs) {
        if (throwOnDequeue) throw new IllegalStateException("dequeue failed");
        outputCalls++;
        if (pendingPts.isEmpty()) return INFO_TRY_AGAIN_LATER;
        long pts = pendingPts.poll();
        int flags = pendingFlags.poll();
        info.offset = 0;
        info.presentationTimeUs = pts;
        if ((flags & BUFFER_FLAG_END_OF_STREAM) != 0) {
            info.size = 0;
            info.flags = BUFFER_FLAG_END_OF_STREAM;
            lastWasEos = true;
        } else {
            info.size = output.length;
            // A real encoder always emits the first frame as an IDR, then one per second.
            boolean key = outputFrames++ == 0 || syncRequested || pts % 1000000L == 0;
            if (syncRequested && outputFrames > 1) syncRequested = false;
            info.flags = key ? BUFFER_FLAG_KEY_FRAME : 0;
            lastWasEos = false;
        }
        return 0;
    }
    public ByteBuffer getOutputBuffer(int index) {
        if (throwOnOutput) throw new IllegalStateException("output failed");
        return ByteBuffer.wrap(output);
    }
    public void releaseOutputBuffer(int index, boolean render) {
        outputBuffersReleased++;
        if (lastWasEos) { eosOutputReleased++; lastWasEos = false; }
    }
    public MediaFormat getOutputFormat() { return outputFormat; }
    public static class BufferInfo {
        public int offset, size, flags;
        public long presentationTimeUs;
    }
}
