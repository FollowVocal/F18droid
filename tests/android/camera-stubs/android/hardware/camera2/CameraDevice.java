package android.hardware.camera2;
import android.os.Handler;
import android.view.Surface;
import java.util.List;
public class CameraDevice {
    public static final int TEMPLATE_PREVIEW = 1;
    public static final int TEMPLATE_STILL_CAPTURE = 2;
    public static final int ERROR_CAMERA_DEVICE = 4;
    public static final int ERROR_CAMERA_SERVICE = 5;
    private final String id;
    public int closeCount;
    public CameraDevice(String id) { this.id = id; }
    public String getId() { return id; }
    public void close() { closeCount++; }
    public CaptureRequest.Builder createCaptureRequest(int template) { return new CaptureRequest.Builder(); }
    public CameraCaptureSession.StateCallback lastSessionCallback;
    public void createCaptureSession(List<Surface> targets, CameraCaptureSession.StateCallback cb, Handler h) {
        lastSessionCallback = cb;
    }
    public static abstract class StateCallback {
        public static final int ERROR_CAMERA_DEVICE = 4;
        public static final int ERROR_CAMERA_SERVICE = 5;
        public abstract void onOpened(CameraDevice d);
        public abstract void onDisconnected(CameraDevice d);
        public abstract void onError(CameraDevice d, int error);
    }
}
