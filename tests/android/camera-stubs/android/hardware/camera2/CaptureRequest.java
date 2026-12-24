package android.hardware.camera2;
import android.view.Surface;
public class CaptureRequest {
    public static final int SCALER_ROTATE_AND_CROP_NONE = 0;
    public static final int SCALER_ROTATE_AND_CROP_90 = 1;
    public static final int SCALER_ROTATE_AND_CROP_180 = 2;
    public static final int SCALER_ROTATE_AND_CROP_270 = 3;
    public static final Object SCALER_ROTATE_AND_CROP = new Object();
    public static final Object CONTROL_ZOOM_RATIO = new Object();
    public static final Object FLASH_MODE = new Object();
    public static final int FLASH_MODE_TORCH = 1;
    public static final Object CONTROL_AF_MODE = new Object();
    public static final int CONTROL_AF_MODE_CONTINUOUS_PICTURE = 4;
    public static final Object CONTROL_AE_MODE = new Object();
    public static final int CONTROL_AE_MODE_ON = 1;
    public static final Object CONTROL_AWB_MODE = new Object();
    public static final int CONTROL_AWB_MODE_AUTO = 1;
    public static final Object LENS_OPTICAL_STABILIZATION_MODE = new Object();
    public static final int LENS_OPTICAL_STABILIZATION_MODE_ON = 1;
    public static final Object JPEG_QUALITY = new Object();
    public static final Object JPEG_ORIENTATION = new Object();
    public static final Object EDGE_MODE = new Object();
    public static final int EDGE_MODE_HIGH_QUALITY = 2;
    public static final Object NOISE_REDUCTION_MODE = new Object();
    public static final int NOISE_REDUCTION_MODE_HIGH_QUALITY = 2;
    public static final class Builder {
        public Builder set(Object key, Object value) { return this; }
        public Builder addTarget(Surface s) { return this; }
        public CaptureRequest build() { return new CaptureRequest(); }
    }
}
