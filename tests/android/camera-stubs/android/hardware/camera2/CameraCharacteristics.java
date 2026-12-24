package android.hardware.camera2;
import java.util.HashMap;
import java.util.Map;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Range;
import android.util.SizeF;
public class CameraCharacteristics {
    public static final class Key<T> {}
    public static final Key<Integer> LENS_FACING = new Key<>();
    public static final Key<Integer> SENSOR_ORIENTATION = new Key<>();
    public static final Key<StreamConfigurationMap> SCALER_STREAM_CONFIGURATION_MAP = new Key<>();
    public static final Key<int[]> REQUEST_AVAILABLE_CAPABILITIES = new Key<>();
    public static final Key<Range<Float>> CONTROL_ZOOM_RATIO_RANGE = new Key<>();
    public static final Key<int[]> SCALER_AVAILABLE_ROTATE_AND_CROP_MODES = new Key<>();
    public static final Key<float[]> LENS_INFO_AVAILABLE_FOCAL_LENGTHS = new Key<>();
    public static final Key<float[]> LENS_INFO_AVAILABLE_APERTURES = new Key<>();
    public static final Key<SizeF> SENSOR_INFO_PHYSICAL_SIZE = new Key<>();
    public static final Key<android.util.Size> SENSOR_INFO_PIXEL_ARRAY_SIZE = new Key<>();
    public static final Key<Float> LENS_INFO_MINIMUM_FOCUS_DISTANCE = new Key<>();
    public static final Key<int[]> CONTROL_AF_AVAILABLE_MODES = new Key<>();
    public static final Key<int[]> CONTROL_AE_AVAILABLE_MODES = new Key<>();
    public static final Key<int[]> CONTROL_AWB_AVAILABLE_MODES = new Key<>();
    public static final Key<int[]> EDGE_AVAILABLE_EDGE_MODES = new Key<>();
    public static final Key<int[]> NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES = new Key<>();
    public static final Key<int[]> LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION = new Key<>();
    public static final int LENS_FACING_FRONT = 0;
    public static final int LENS_FACING_BACK = 1;
    public static final int REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE = 6;
    private final Map<Key<?>, Object> values = new HashMap<>();
    public <T> void put(Key<T> key, T value) { values.put(key, value); }
    @SuppressWarnings("unchecked")
    public <T> T get(Key<T> key) { return (T)values.get(key); }
    public java.util.Set<String> getPhysicalCameraIds() { return java.util.Collections.emptySet(); }
}
