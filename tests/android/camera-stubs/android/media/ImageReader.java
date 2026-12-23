package android.media;
import java.nio.ByteBuffer;
public class ImageReader implements AutoCloseable {
    public static ImageReader newInstance(int w, int h, int f, int max) { return new ImageReader(); }
    public void setOnImageAvailableListener(OnImageAvailableListener l, android.os.Handler h) {}
    public Image acquireNextImage() { return null; }
    public Image acquireLatestImage() { return null; }
    public android.view.Surface getSurface() { return new android.view.Surface(); }
    public int getWidth() { return 0; }
    public int getHeight() { return 0; }
    public void close() {}
    public interface OnImageAvailableListener { void onImageAvailable(ImageReader reader); }
}
