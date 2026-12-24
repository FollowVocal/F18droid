package android.os;
import java.io.File;
public class Environment {
    public static final String DIRECTORY_DCIM = "DCIM";
    public static File getExternalStorageDirectory() {
        return new File("/storage/emulated/0");
    }
    public static File getExternalStoragePublicDirectory(String type) {
        return new File(System.getProperty("java.io.tmpdir", "/tmp"), type);
    }
}
