package android.content;
import android.content.res.Resources;
public abstract class Context {
    public abstract <T> T getSystemService(Class<T> serviceClass);
    public abstract Resources getResources();
    public abstract int checkSelfPermission(String permission);
    public abstract void requestPermissions(String[] permissions, int requestCode);
}
