package android.content;

import android.net.Uri;

public class Intent {
    public static final String ACTION_SEND = "android.intent.action.SEND";
    public static final String EXTRA_STREAM = "android.intent.extra.STREAM";
    public static final String EXTRA_TEXT = "android.intent.extra.TEXT";
    public static final String EXTRA_SUBJECT = "android.intent.extra.SUBJECT";
    public static final int FLAG_GRANT_READ_URI_PERMISSION = 1;
    public static final String EXTRA_EXCLUDE_COMPONENTS = "android.intent.extra.EXCLUDE_COMPONENTS";

    public String action, type, text, subject;
    public Uri stream, clipUri;
    public String clipLabel;
    public int flags;
    public ComponentName[] excluded;
    public Intent wrapped;

    public Intent() {}
    public Intent(String action) { this.action = action; }
    public Intent setType(String type) { this.type = type; return this; }
    public Intent putExtra(String key, String value) {
        if (EXTRA_TEXT.equals(key)) text = value;
        else if (EXTRA_SUBJECT.equals(key)) subject = value;
        return this;
    }
    public Intent putExtra(String key, Uri value) { stream = value; return this; }
    public Intent putExtra(String key, ComponentName[] value) { excluded = value; return this; }
    public Intent addFlags(int flags) { this.flags |= flags; return this; }
    public Intent setClipData(ClipData clip) {
        clipLabel = clip.label;
        clipUri = clip.uri;
        return this;
    }
    public static Intent createChooser(Intent target, CharSequence title) {
        Intent chooser = new Intent("android.intent.action.CHOOSER");
        chooser.wrapped = target;
        chooser.text = String.valueOf(title);
        return chooser;
    }
}
