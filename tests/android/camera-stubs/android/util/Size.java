package android.util;
public final class Size {
    private final int w, h;
    public Size(int w, int h) { this.w = w; this.h = h; }
    public int getWidth() { return w; }
    public int getHeight() { return h; }
    public boolean equals(Object o) { return o instanceof Size && ((Size)o).w == w && ((Size)o).h == h; }
    public int hashCode() { return w * 31 + h; }
    public String toString() { return w + "x" + h; }
}
