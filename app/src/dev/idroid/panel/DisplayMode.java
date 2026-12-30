// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure layout arithmetic for how the guest panel is placed in this view.
 *
 * AUTO keeps the historical behaviour (FIT). FIT and FILL always preserve the guest's pixel
 * aspect: FIT leaves black bars, FILL lets the panel rectangle overflow the view so the
 * SurfaceView/SurfaceControl clip crops the edges instead of stretching them. NATIVE places one
 * guest pixel on one Android physical pixel when it fits, and falls back to FIT when the guest
 * panel is larger than this view. Keeping this class free of Android imports lets the host tests
 * exercise the same arithmetic the app runs.
 */
final class DisplayMode {
    enum Mode {
        AUTO, FIT, FILL, NATIVE;

        String key() { return name().toLowerCase(java.util.Locale.ROOT); }

        static Mode fromStored(String value) {
            if (value != null) {
                String s = value.trim();
                for (Mode m : values()) {
                    if (m.name().equalsIgnoreCase(s) || m.key().equalsIgnoreCase(s)) return m;
                }
            }
            return AUTO;
        }
    }

    static final class Rect {
        final int left, top, right, bottom;

        Rect(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        int width() { return right - left; }
        int height() { return bottom - top; }
    }

    static final int REFERENCE_WIDTH = 1170;
    static final int REFERENCE_HEIGHT = 2532;

    /**
     * Places a guest panel of guestWidth x guestHeight display pixels in a viewWidth x viewHeight
     * Android view. guestAspect is only the fallback when either guest dimension is not known.
     */
    static Rect layout(Mode mode, int viewWidth, int viewHeight, float guestAspect,
                       int guestWidth, int guestHeight) {
        if (viewWidth <= 0 || viewHeight <= 0) return new Rect(0, 0, 0, 0);
        Mode effective = mode == null ? Mode.AUTO : mode;
        int gw = guestWidth;
        int gh = guestHeight;
        if (gw <= 0 || gh <= 0) {
            float aspect = guestAspect > 0f && !Float.isNaN(guestAspect)
                    ? guestAspect : (float) REFERENCE_WIDTH / REFERENCE_HEIGHT;
            gw = REFERENCE_WIDTH;
            gh = Math.max(1, Math.round(gw / aspect));
        }
        double fit = Math.min(viewWidth / (double) gw, viewHeight / (double) gh);
        double scale;
        switch (effective) {
            case FILL:
                scale = Math.max(viewWidth / (double) gw, viewHeight / (double) gh);
                break;
            case NATIVE:
                scale = Math.min(1d, fit);
                break;
            case AUTO:
            case FIT:
            default:
                scale = fit;
                break;
        }
        double w = gw * scale;
        double h = gh * scale;
        double left = (viewWidth - w) / 2d;
        double top = (viewHeight - h) / 2d;
        int l = (int) Math.round(left);
        int t = (int) Math.round(top);
        int r = (int) Math.round(left + w);
        int b = (int) Math.round(top + h);
        if (r <= l) r = l + 1;
        if (b <= t) b = t + 1;
        return new Rect(l, t, r, b);
    }

    /** The exact integer frame shared by rendering, touch and cutout positioning. */
    static Rect placement(Mode mode, boolean pixelPerfect, int width, int height,
                          float aspect, int guestWidth, int guestHeight) {
        if (pixelPerfect && guestWidth > 0 && guestHeight > 0
                && guestWidth <= width && guestHeight <= height) {
            int left = Math.round((width - guestWidth) / 2f);
            int top = Math.round((height - guestHeight) / 2f);
            return new Rect(left, top, left + guestWidth, top + guestHeight);
        }
        if (hairlineSnap(mode, width, height, aspect, guestWidth, guestHeight))
            return new Rect(0, 0, width, height);
        return layout(mode, width, height, aspect, guestWidth, guestHeight);
    }

    /**
     * Upstream #1860 hairline compensation: a guest height rounded to an even point can leave
     * a one-pixel edge inside a screen whose physical aspect otherwise matches. In AUTO/FIT
     * (and NATIVE only when it had to fall back to FIT), a difference within 1/320 of the view
     * width uses the full view rectangle. FILL is never altered, and 1:1 NATIVE is never
     * stretched; callers use the same returned rectangle for the layer and touch mapping.
     */
    static boolean hairlineSnap(Mode mode, int viewWidth, int viewHeight, float guestAspect,
                                int guestWidth, int guestHeight) {
        if (viewWidth <= 0 || viewHeight <= 0 || guestAspect <= 0f || Float.isNaN(guestAspect)) return false;
        Mode effective = mode == null ? Mode.AUTO : mode;
        if (effective == Mode.FILL) return false;
        if (effective == Mode.NATIVE && guestWidth > 0 && guestHeight > 0
                && guestWidth <= viewWidth && guestHeight <= viewHeight) return false;
        return Math.abs(viewWidth / guestAspect - viewHeight) <= viewWidth / 320f;
    }

    /** The part of the panel rectangle actually visible inside the view. */
    static Rect visible(Rect panel, int viewWidth, int viewHeight) {
        int l = Math.max(panel.left, 0);
        int t = Math.max(panel.top, 0);
        int r = Math.min(panel.right, viewWidth);
        int b = Math.min(panel.bottom, viewHeight);
        if (r < l) r = l;
        if (b < t) b = t;
        return new Rect(l, t, r, b);
    }

    /** A view-pixel X mapped to the guest panel's 0..1 space (letterbox clamps at the rim). */
    static float normalizedX(Rect panel, float px) {
        return normalizedX(panel.left, panel.right, px);
    }

    static float normalizedX(float left, float right, float px) {
        float width = right - left;
        if (width <= 0f) return 0f;
        return Math.max(0f, Math.min(1f, (px - left) / width));
    }

    /** A view-pixel Y mapped to the guest panel's 0..1 space. */
    static float normalizedY(Rect panel, float py) {
        return normalizedY(panel.top, panel.bottom, py);
    }

    static float normalizedY(float top, float bottom, float py) {
        float height = bottom - top;
        if (height <= 0f) return 0f;
        return Math.max(0f, Math.min(1f, (py - top) / height));
    }

    private DisplayMode() {}
}