package android.app;
import android.content.Context;
import android.content.res.Resources;
import android.hardware.camera2.CameraManager;
public class Activity extends Context {
    public CameraManager cameraManager;
    public Resources resources = new Resources();
    @SuppressWarnings("unchecked")
    public <T> T getSystemService(Class<T> serviceClass) {
        if (serviceClass == CameraManager.class) return (T)cameraManager;
        return null;
    }
    public Resources getResources() { return resources; }
    public void runOnUiThread(Runnable r) { r.run(); }
    public int checkSelfPermission(String permission) { return 0; }
    public void requestPermissions(String[] permissions, int requestCode) {}
}
