package android.content;

import java.io.File;

/** Minimal host Context stub for Device selection + phoneDisplay compile. */
public class Context {
    public static final int MODE_PRIVATE = 0;
    private final File files;
    public Context(File files) { this.files = files; }
    public File getFilesDir() { return files; }
    public <T> T getSystemService(Class<T> serviceClass) { return null; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        return new SharedPreferences() { public boolean getBoolean(String key, boolean def) { return def; } };
    }
}
