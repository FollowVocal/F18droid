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
    public static final class Builder {
        public Builder set(Object key, Object value) { return this; }
        public Builder addTarget(Surface s) { return this; }
        public CaptureRequest build() { return new CaptureRequest(); }
    }
}
