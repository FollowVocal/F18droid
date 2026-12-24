package android.hardware.camera2;
import android.os.Handler;
import java.util.*;
public class CameraManager {
    public final List<String> ids = new ArrayList<>();
    public final Map<String, CameraCharacteristics> characteristics = new HashMap<>();
    public String openedId;
    public CameraDevice.StateCallback lastCallback;
    public int openCalls;
    public String[] getCameraIdList() throws CameraAccessException { return ids.toArray(new String[0]); }
    public CameraCharacteristics getCameraCharacteristics(String id) throws CameraAccessException {
        CameraCharacteristics c = characteristics.get(id);
        if (c == null) throw new IllegalArgumentException(id);
        return c;
    }
    public void openCamera(String id, CameraDevice.StateCallback cb, Handler h) throws CameraAccessException {
        openCalls++; openedId = id; lastCallback = cb;
    }
    public static abstract class AvailabilityCallback {
        public void onCameraAvailable(String id) {}
        public void onCameraAccessPrioritiesChanged() {}
    }
    public void registerAvailabilityCallback(AvailabilityCallback cb, Handler h) {}
    public void unregisterAvailabilityCallback(AvailabilityCallback cb) {}
}
