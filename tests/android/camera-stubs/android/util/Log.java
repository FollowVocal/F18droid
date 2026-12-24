package android.util;
import java.util.ArrayList;
import java.util.List;
public final class Log {
    public static final List<String> MESSAGES = new ArrayList<>();
    public static int i(String tag, String msg) { MESSAGES.add(tag + ": " + msg); return 0; }
    public static int w(String tag, String msg) { MESSAGES.add(tag + ": " + msg); return 0; }
    public static int w(String tag, String msg, Throwable t) { MESSAGES.add(tag + ": " + msg + " " + t); return 0; }
    public static int e(String tag, String msg) { MESSAGES.add(tag + ": " + msg); return 0; }
    public static int e(String tag, String msg, Throwable t) { MESSAGES.add(tag + ": " + msg + " " + t); return 0; }
}
