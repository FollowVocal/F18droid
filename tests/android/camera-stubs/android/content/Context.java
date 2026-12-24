package android.content;
import android.content.res.Resources;
import java.io.File;
public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public abstract <T> T getSystemService(Class<T> serviceClass);
    public abstract Resources getResources();
    public abstract int checkSelfPermission(String permission);
    public abstract void requestPermissions(String[] permissions, int requestCode);
    public SharedPreferences getSharedPreferences(String name, int mode) { return null; }
    public Context getApplicationContext() { return this; }
    public File getCacheDir() { return new File(System.getProperty("java.io.tmpdir", "/tmp")); }
    public ContentResolver getContentResolver() { return new ContentResolver(); }
}
