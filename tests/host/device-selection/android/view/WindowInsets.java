package android.view;

import android.graphics.Insets;

public final class WindowInsets {
    public static final class Type {
        public static int navigationBars() { return 0; }
        public static int mandatorySystemGestures() { return 1; }
    }
    public Insets getInsets(int type) { return Insets.of(0, 0, 0); }
    public Insets getInsetsIgnoringVisibility(int type) { return Insets.of(0, 0, 0); }
}
