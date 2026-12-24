package android.media;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
public class MediaFormat {
    public static final String MIMETYPE_VIDEO_AVC = "video/avc";
    public static final String KEY_COLOR_FORMAT = "color-format";
    public static final String KEY_FRAME_RATE = "frame-rate";
    public static final String KEY_BIT_RATE = "bitrate";
    public static final String KEY_I_FRAME_INTERVAL = "i-frame-interval";
    public static final String KEY_MAX_B_FRAMES = "max-b-frames";
    public static final String KEY_LATENCY = "latency";
    public static final String KEY_PRIORITY = "priority";
    public static final String KEY_COLOR_STANDARD = "color-standard";
    public static final String KEY_COLOR_RANGE = "color-range";
    public static final String KEY_COLOR_TRANSFER = "color-transfer";
    public static final String KEY_STRIDE = "stride";
    public static final String KEY_SLICE_HEIGHT = "slice-height";
    public static final String KEY_WIDTH = "width";
    public static final String KEY_HEIGHT = "height";
    public static final int COLOR_STANDARD_BT601_NTSC = 4;
    public static final int COLOR_RANGE_LIMITED = 2;
    public static final int COLOR_TRANSFER_SDR_VIDEO = 3;
    public final Map<String, Object> values = new HashMap<>();
    public static MediaFormat createVideoFormat(String mime, int width, int height) {
        MediaFormat f = new MediaFormat();
        f.values.put("mime", mime); f.values.put(KEY_WIDTH, width); f.values.put(KEY_HEIGHT, height);
        return f;
    }
    public void setInteger(String key, int value) { values.put(key, value); }
    public int getInteger(String key) { return (Integer) values.get(key); }
    public int getInteger(String key, int def) { return values.containsKey(key) ? (Integer) values.get(key) : def; }
    public void setByteBuffer(String key, ByteBuffer b) { values.put(key, b); }
    public ByteBuffer getByteBuffer(String key) { return (ByteBuffer) values.get(key); }
}
