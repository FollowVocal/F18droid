package android.media;
import java.io.IOException;
import java.io.InputStream;
public class ExifInterface {
    public static final int ORIENTATION_UNDEFINED = 0;
    public static final int ORIENTATION_NORMAL = 1;
    public static final int ORIENTATION_ROTATE_180 = 3;
    public static final int ORIENTATION_ROTATE_90 = 6;
    public static final int ORIENTATION_ROTATE_270 = 8;
    public static final String TAG_ORIENTATION = "Orientation";
    public static int nextOrientation = ORIENTATION_NORMAL;
    private int orientation = ORIENTATION_NORMAL;
    public ExifInterface(InputStream in) throws IOException { orientation = nextOrientation; }
    public ExifInterface(String filename) throws IOException { orientation = nextOrientation; }
    public int getAttributeInt(String tag, int defaultValue) {
        return TAG_ORIENTATION.equals(tag) ? orientation : defaultValue;
    }
    public void setAttribute(String tag, String value) {
        if (TAG_ORIENTATION.equals(tag)) orientation = Integer.parseInt(value);
    }
    public void saveAttributes() {}
}
