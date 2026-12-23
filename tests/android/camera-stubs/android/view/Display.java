package android.view;
public class Display {
    public static final int DEFAULT_DISPLAY = 0;
    public static class Mode {
        public int getPhysicalWidth() { return 1080; }
        public int getPhysicalHeight() { return 1920; }
    }
    public Mode getMode() { return new Mode(); }
}
