package android.view;

public class Display {
    public static final int DEFAULT_DISPLAY = 0;
    public static class Mode {
        public int getPhysicalWidth() { return 0; }
        public int getPhysicalHeight() { return 0; }
    }
    public Mode getMode() { return null; }
}
