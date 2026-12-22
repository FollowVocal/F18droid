package android.content;

import android.net.Uri;

public class ClipData {
    public final String label;
    public final Uri uri;
    private ClipData(String label, Uri uri) { this.label = label; this.uri = uri; }
    public static ClipData newRawUri(CharSequence label, Uri uri) {
        return new ClipData(String.valueOf(label), uri);
    }
}
