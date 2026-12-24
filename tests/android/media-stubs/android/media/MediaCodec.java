package android.media;
import android.os.Bundle;
import java.nio.ByteBuffer;
public class MediaCodec {
    public static final int CONFIGURE_FLAG_ENCODE = 1;
    public static final int INFO_TRY_AGAIN_LATER = -1;
    public static final int BUFFER_FLAG_CODEC_CONFIG = 2;
    public static final int BUFFER_FLAG_KEY_FRAME = 1;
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
    public String getName() { return name; }
    public MediaFormat getInputFormat() { return outputFormat != null ? outputFormat : format; }
    public void setParameters(Bundle b) {}
    public int dequeueInputBuffer(long timeoutUs) { return 0; }
    public ByteBuffer getInputBuffer(int index) {
        int w = format.getInteger(MediaFormat.KEY_WIDTH, 16);
        int h = format.getInteger(MediaFormat.KEY_HEIGHT, 16);
        return ByteBuffer.allocate(w * h * 3);
    }
    public void queueInputBuffer(int index, int offset, int size, long pts, int flags) {
        lastQueuedPts = pts;
        queuedPts = pts;
    }
    public int dequeueOutputBuffer(BufferInfo info, long timeoutUs) {
        outputCalls++;
        info.offset = 0; info.size = output.length;
        info.presentationTimeUs = lastQueuedPts;
        info.flags = 0;
        return 0;
    }
    public ByteBuffer getOutputBuffer(int index) { return ByteBuffer.wrap(output); }
    public void releaseOutputBuffer(int index, boolean render) {}
    public MediaFormat getOutputFormat() { return outputFormat; }
    public static class BufferInfo {
        public int offset, size, flags;
        public long presentationTimeUs;
    }
}
