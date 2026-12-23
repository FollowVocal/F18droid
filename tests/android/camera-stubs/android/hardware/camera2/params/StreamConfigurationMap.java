package android.hardware.camera2.params;
import android.util.Size;
public class StreamConfigurationMap {
    private final Size[] yuv;
    public StreamConfigurationMap(Size[] yuv) { this.yuv = yuv; }
    public Size[] getOutputSizes(int format) { return yuv; }
}
