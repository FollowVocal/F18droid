package android.hardware.display;
import android.view.Display;
public class DisplayManager {
    public static final int DEFAULT_DISPLAY = 0;
    public Display getDisplay(int id) { return new Display(); }
}
