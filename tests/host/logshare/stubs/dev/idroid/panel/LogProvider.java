package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import java.io.File;

public final class LogProvider {
    static File DIR;
    static File dir(Context context) { return DIR; }
    static Uri uri(Activity activity, File file) {
        return new Uri("content://logs/" + file.getName());
    }
}
