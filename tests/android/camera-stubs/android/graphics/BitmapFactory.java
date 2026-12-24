package android.graphics;
public final class BitmapFactory {
    public static final class Options { public Bitmap.Config inPreferredConfig; }
    public static Bitmap nextBitmap;
    public static Bitmap decodeByteArray(byte[] data, int offset, int length, Options opts) {
        return nextBitmap;
    }
}
