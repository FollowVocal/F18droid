package android.media;
public class Image implements AutoCloseable {
    public static class Plane {
        public java.nio.ByteBuffer getBuffer() { return java.nio.ByteBuffer.allocate(0); }
        public int getRowStride() { return 0; }
        public int getPixelStride() { return 1; }
    }
    public long getTimestamp() { return 0; }
    public int getWidth() { return 0; }
    public int getHeight() { return 0; }
    public Plane[] getPlanes() { return new Plane[0]; }
    public void close() {}
}
