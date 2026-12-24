package android.view;
public class Display {
    public static final int DEFAULT_DISPLAY = 0;
    public static class Mode {
        public int getPhysicalWidth() { return 1080; }
        public int getPhysicalHeight() { return 1920; }
    }
    public static final int ROTATION_0 = 0;
    public static final int ROTATION_90 = 1;
    public static final int ROTATION_180 = 2;
    public static final int ROTATION_270 = 3;
    public int rotation = ROTATION_0;
    public int getRotation() { return rotation; }
    public Mode getMode() { return new Mode(); }
}
