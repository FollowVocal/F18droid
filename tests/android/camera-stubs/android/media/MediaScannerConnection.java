package android.media;

import android.content.Context;
import android.net.Uri;

/** Offline stand-in for the public MediaScannerConnection.scanFile API. */
public class MediaScannerConnection {
    public interface OnScanCompletedListener {
        void onScanCompleted(String path, Uri uri);
    }
    public static int scanCount;
    public static String lastPath;
    public static java.util.function.Consumer<String> hook;

    public static void scanFile(Context context, String[] paths, String[] mimeTypes,
                                OnScanCompletedListener listener) {
        scanCount++;
        String path = paths != null && paths.length > 0 ? paths[0] : null;
        lastPath = path;
        if (hook != null && path != null) hook.accept(path);
        if (listener != null) listener.onScanCompleted(path, null);
    }

    public static void reset() {
        scanCount = 0; lastPath = null; hook = null;
    }
}
