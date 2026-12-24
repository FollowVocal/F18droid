package android.hardware.camera2;
import android.os.Handler;
public class CameraCaptureSession {
    public int repeatCalls;
    public int closeCalls;
    public void close() { closeCalls++; }
    public void setRepeatingRequest(CaptureRequest request, CaptureCallback cb, Handler h) throws CameraAccessException { repeatCalls++; }
    public void capture(CaptureRequest request, CaptureCallback cb, Handler h) throws CameraAccessException {}
    public static abstract class StateCallback {
        public abstract void onConfigured(CameraCaptureSession session);
        public abstract void onConfigureFailed(CameraCaptureSession session);
    }
    public static abstract class CaptureCallback {
        public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest req, TotalCaptureResult result) {}
        public void onCaptureFailed(CameraCaptureSession s, CaptureRequest req, CaptureFailure failure) {}
    }
}
