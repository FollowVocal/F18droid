package android.content;

public class ComponentName {
    public final String name;
    public ComponentName(Context context, Class<?> cls) { this.name = cls.getName(); }
}
