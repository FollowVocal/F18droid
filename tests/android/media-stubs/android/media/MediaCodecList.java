package android.media;
import java.util.ArrayList;
import java.util.List;
public final class MediaCodecList {
    public static final int REGULAR_CODECS = 0;
    public static final List<MediaCodecInfo> infos = new ArrayList<>();
    public MediaCodecList(int mode) {}
    public MediaCodecInfo[] getCodecInfos() { return infos.toArray(new MediaCodecInfo[0]); }
}
