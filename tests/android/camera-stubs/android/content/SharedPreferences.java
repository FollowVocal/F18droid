package android.content;
import java.util.Set;
public interface SharedPreferences {
    boolean getBoolean(String key, boolean def);
    Set<String> getStringSet(String key, Set<String> def);
    Editor edit();
    interface Editor {
        Editor putBoolean(String key, boolean value);
        Editor putStringSet(String key, Set<String> values);
        void apply();
    }
}
