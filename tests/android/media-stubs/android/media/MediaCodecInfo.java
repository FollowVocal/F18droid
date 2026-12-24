package android.media;
import android.util.Range;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
public class MediaCodecInfo {
    public String name = "fake.avc.encoder";
    public boolean encoder = true, alias = false, hardware = true, software = false;
    public String[] types = new String[]{MediaFormat.MIMETYPE_VIDEO_AVC};
    public int[] colorFormats = new int[]{19};
    public int bitrateMin = 0, bitrateMax = 0;
    public boolean formatSupported = true;
    public String getName() { return name; }
    public boolean isEncoder() { return encoder; }
    public boolean isAlias() { return alias; }
    public boolean isHardwareAccelerated() { return hardware; }
    public boolean isSoftwareOnly() { return software; }
    public String[] getSupportedTypes() { return types; }
    public CodecCapabilities getCapabilitiesForType(String type) {
        return new CodecCapabilities(this);
    }
    public static class CodecCapabilities {
        public static final int COLOR_FormatYUV420SemiPlanar = 19;
        public int[] colorFormats;
        private final MediaCodecInfo info;
        CodecCapabilities(MediaCodecInfo info) { this.info = info; this.colorFormats = info.colorFormats; }
        public VideoCapabilities getVideoCapabilities() { return new VideoCapabilities(info); }
        public boolean isFormatSupported(MediaFormat format) { return info.formatSupported; }
    }
    public static class VideoCapabilities {
        private final MediaCodecInfo info;
        VideoCapabilities(MediaCodecInfo info) { this.info = info; }
        public Range<Integer> getBitrateRange() { return new Range<>(info.bitrateMin, info.bitrateMax); }
    }
}
