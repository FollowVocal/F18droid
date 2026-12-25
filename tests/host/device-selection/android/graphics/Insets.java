package android.graphics;

public final class Insets {
    public final int left, right, bottom;
    public Insets(int left, int right, int bottom) { this.left = left; this.right = right; this.bottom = bottom; }
    public static Insets of(int left, int right, int bottom) { return new Insets(left, right, bottom); }
}
