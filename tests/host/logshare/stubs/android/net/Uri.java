package android.net;

public class Uri {
    public final String value;
    public Uri(String value) { this.value = value; }
    @Override public String toString() { return value; }
}
