package android.graphics;
public class Bitmap {
    public enum Config { ARGB_8888 }
    private final int width, height;
    private final int[] pixels;
    private Bitmap(int w, int h) {
        width = w; height = h;
        pixels = new int[Math.max(0, w * h)];
        for (int i = 0; i < pixels.length; i++) pixels[i] = 0xFF808080;
    }
    public static Bitmap createBitmap(int w, int h, Config c) { return new Bitmap(w, h); }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public void getPixels(int[] dst, int offset, int stride, int x, int y, int w, int h) {
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                int sy = y + row, sx = x + col;
                dst[offset + row * stride + col] =
                        (sy >= 0 && sy < height && sx >= 0 && sx < width)
                                ? pixels[sy * width + sx] : 0xFF808080;
            }
        }
    }
    public void recycle() {}
}
