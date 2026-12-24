package android.hardware.camera2;
public class CaptureResult {
    public static final Key<Integer> CONTROL_AF_STATE = new Key<>();
    public static final Key<String> LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID = new Key<>();
    public static final Key<Float> CONTROL_ZOOM_RATIO = new Key<>();
    public static final Key<Long> SENSOR_TIMESTAMP = new Key<>();
    public static final int CONTROL_AF_STATE_INACTIVE = 0;
    public static final int CONTROL_AF_STATE_PASSIVE_SCAN = 1;
    public static final int CONTROL_AF_STATE_ACTIVE_SCAN = 2;
    public static final class Key<T> {}
    @SuppressWarnings("unchecked")
    public <T> T get(Key<T> key) { return null; }
}
