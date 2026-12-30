// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** The phone's logical size and the pixels drawn per point, fixed for one boot. */
final class PhoneDisplay {
    static final String PREFS = "phone-display", WIDTH = "points", SCALE = "scale";
    static final String PIXEL_PERFECT = "pixel-perfect";
    static final int AUTO = -1;
    /** The original default logical width used when a requested width is missing or invalid. */
    static final int DEFAULT_WIDTH = 390;
    // The widths offered by the app and accepted by kernel/identity.cpp. #1896 adds 406 pt:
    // at 3x it is 1218 pixels wide, close to the native width of several tall Android panels.
    static final int[] WIDTHS = {320, 346, 360, 390, 406, 460, 520};

    /**
     * Hardware-profile-driven display limits. Every accepted points width, the default
     * width, the native panel geometry and the aspect bounds come from the selected
     * Device profile; kernel/device_profile.cpp carries the identical values for ikernel.
     * D27 (iPhone14,7) keeps the upstream list and 390 pt default unchanged; D93
     * (iPhone17,1) adds its native 402 pt (1206x2622 @3x) as the default.
     */
    static final class Profile {
        final String productType;
        final int defaultPoints;
        final int[] widths;
        final int nativeWidth, nativeHeight, nativePpi;
        final int minAspectNum, minAspectDen, maxAspectNum, maxAspectDen;

        Profile(String productType, int defaultPoints, int[] widths,
                int nativeWidth, int nativeHeight, int nativePpi,
                int minAspectNum, int minAspectDen, int maxAspectNum, int maxAspectDen) {
            this.productType = productType;
            this.defaultPoints = defaultPoints;
            this.widths = widths.clone();
            this.nativeWidth = nativeWidth;
            this.nativeHeight = nativeHeight;
            this.nativePpi = nativePpi;
            this.minAspectNum = minAspectNum;
            this.minAspectDen = minAspectDen;
            this.maxAspectNum = maxAspectNum;
            this.maxAspectDen = maxAspectDen;
        }

        int standardHeight() {
            return 2 * ((defaultPoints * minAspectNum + minAspectDen) / (2 * minAspectDen)) * 3;
        }
    }

    static final Profile D27 = new Profile("iPhone14,7", DEFAULT_WIDTH, WIDTHS,
            1170, 2532, 460, 844, 390, 21, 9);
    static final Profile D93 = new Profile("iPhone17,1", 402,
            new int[]{320, 346, 360, 390, 402, 406, 460, 520},
            1206, 2622, 460, 874, 402, 21, 9);

    static Profile profileForModel(String productType) {
        return "iPhone17,1".equals(productType) ? D93 : D27;
    }

    private final int shortSide, longSide;
    final Profile profile;
    final int points, quality, scale, width, height;

    PhoneDisplay(int requested, int quality) {
        this(D27, requested, quality, false, 0, 0);
    }

    PhoneDisplay(int requested, int quality, boolean saving) {
        this(D27, requested, quality, saving, 0, 0);
    }

    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide) {
        this(D27, requested, quality, saving, shortSide, longSide);
    }

    /**
     * Physical host sides are the panel's short and long sides (0 when unknown). Keeping the
     * selected iPhone width and backing scale while deriving the logical height from the host
     * aspect is upstream #1860: it lets tall Android screens use the iPhone layout without
     * stretching the guest framebuffer. The profile supplies its native aspect and width
     * limits instead of a fixed A15-only list.
     */
    PhoneDisplay(Profile profile, int requested, int quality, boolean saving, int shortSide, int longSide) {
        this.profile = profile == null ? D27 : profile;
        this.shortSide = shortSide;
        this.longSide = longSide;
        int valid = this.profile.defaultPoints;
        for (int w : this.profile.widths) if (w == requested) valid = w;
        points = valid;
        this.quality = quality == AUTO || quality == 2 ? quality : 3;
        scale = this.quality == AUTO ? (saving ? 2 : 3) : this.quality;
        width = points * scale;
        // Round in points first so both backing scales have the same layout and even pixels.
        // Extend the iPhone layout on tall phones, up to 21:9. Keep the profile's native
        // layout on tablets, foldable inner displays and unusually long/short screens.
        final float nativeRatio = (float) this.profile.nativeHeight / this.profile.nativeWidth;
        final float minRatio = (float) this.profile.minAspectNum / this.profile.minAspectDen;
        final float maxRatio = (float) this.profile.maxAspectNum / this.profile.maxAspectDen;
        float ratio = shortSide > 0 ? (float) longSide / shortSide : 0;
        if (ratio < minRatio || ratio > maxRatio) ratio = nativeRatio;
        height = 2 * Math.round(points * ratio / 2) * scale;
    }

    /** Usable host sides after subtracting the persistent Android navigation bar. */
    static int[] usablePanel(int width, int height, int navLeft, int navRight, int navBottom, boolean keepNav) {
        if (width <= 0 || height <= 0) return new int[]{0, 0};
        int w = width, h = height;
        if (keepNav) {
            int usableW = width - Math.max(0, navLeft) - Math.max(0, navRight);
            int usableH = height - Math.max(0, navBottom);
            if (usableW > 0 && usableH > 0) { w = usableW; h = usableH; }
        }
        return new int[]{Math.min(w, h), Math.max(w, h)};
    }


    /**
     * The camera hole in the middle of the panel's top edge as "centre,width,height" in the
     * guest's points, the centre from the top; or null when there is none, or a picture of this
     * shape cannot align with it. The panel content is fitted and centred in the area above the
     * persistent navigation bar (PanelView), so a small centred letterbox (D93 402 pt: ~4.7 pt
     * top and bottom) is accounted for rather than rejected: the hole's circular end is clamped
     * to the visible frame. Pillarboxed tablets/foldables and oversized bars stay stock.
     */
    static String cameraHole(int width, int height, int scale, int navigation, int turns,
            int panelWidth, int panelHeight, float left, float top, float right, float bottom) {
        return cutout(width, height, scale, 0, 0, navigation, turns, panelWidth, panelHeight,
                left, top, right, bottom, false, DisplayMode.Mode.FIT, false).spec;
    }

    static final class Cutout {
        final String kind, reason, spec;
        final float centre, width, height, clearance;

        Cutout(String kind, String reason, float centre, float width, float height) {
            this.kind = kind;
            this.reason = reason;
            this.centre = centre;
            this.width = width;
            this.height = height;
            this.clearance = centre - Math.max(28f, height + 4f) / 2;
            spec = reason == null ? String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f",
                    centre, width, height) : null;
        }
    }

    private static Cutout rejected(String kind, String reason) {
        return new Cutout(kind, reason, 0, 0, 0);
    }

    static Cutout cutout(int width, int height, int scale, int navLeft, int navRight,
            int navBottom, int turns, int panelWidth, int panelHeight, float left, float top,
            float right, float bottom, boolean rectangle, DisplayMode.Mode mode, boolean pixelPerfect) {
        if (turns < 0 || turns > 3 || width <= 0 || height <= 0 || scale <= 0
                || !Float.isFinite(left) || !Float.isFinite(top) || !Float.isFinite(right)
                || !Float.isFinite(bottom) || left < 0 || top < 0 || right > panelWidth
                || bottom > panelHeight || right <= left || bottom <= top)
            return rejected("invalid", "invalid dimensions or coordinates");
        if (turns > 0)
            return cutout(width, height, scale, navLeft, navRight, navBottom, turns - 1,
                    panelHeight, panelWidth, panelHeight - bottom, left, panelHeight - top, right,
                    rectangle, mode, pixelPerfect);
        int paneW = panelWidth - navLeft - navRight, paneH = panelHeight - navBottom;
        if (navLeft < 0 || navRight < 0 || navBottom < 0 || paneW <= 0 || paneH <= 0
                || panelHeight <= panelWidth)
            return rejected("invalid", "invalid portrait pane");
        DisplayMode.Rect frame = DisplayMode.placement(mode, pixelPerfect, paneW, paneH,
                (float) width / height, width, height);
        return cutoutAtFrame(width, height, scale, paneW, paneH,
                navLeft + frame.left, frame.top, navLeft + frame.right, frame.bottom,
                left, top, right, bottom, rectangle);
    }

    /**
     * Classifies a cutout against the rectangle the panel is actually drawn in, in display
     * pixels (frameLeft..frameBottom include the view's offset on the display). This is the
     * runtime path used when PanelView lays the panel out again after a mode, Pixel-perfect,
     * navigation-bar or size change, so the hole and the status bar follow the real drawing
     * rectangle instead of a boot-time prediction.
     */
    static Cutout cutoutAtFrame(int width, int height, int scale, int paneWidth, int paneHeight,
            float frameLeft, float frameTop, float frameRight, float frameBottom,
            float left, float top, float right, float bottom, boolean rectangle) {
        if (width <= 0 || height <= 0 || scale <= 0 || paneWidth <= 0 || paneHeight <= 0
                || !Float.isFinite(frameLeft) || !Float.isFinite(frameTop)
                || !Float.isFinite(frameRight) || !Float.isFinite(frameBottom)
                || !Float.isFinite(left) || !Float.isFinite(top) || !Float.isFinite(right)
                || !Float.isFinite(bottom) || right <= left || bottom <= top
                || frameRight <= frameLeft || frameBottom <= frameTop)
            return rejected("invalid", "invalid dimensions or coordinates");
        float frameW = frameRight - frameLeft, frameH = frameBottom - frameTop;
        float pointX = scale * frameW / width;
        float pointY = scale * frameH / height;
        float across = (right - left) / pointX;
        float x = ((left + right) / 2 - frameLeft) / pointX;
        // Classify against the OEM edge first. A small top letterbox is a
        // rendering offset, never evidence that a floating circle is a window.
        float from = (top - frameTop) / pointY;
        float to = (bottom - frameTop) / pointY;
        if (across > width * 0.3f / pointX || across > 130)
            return rejected("notch", "too wide");
        if (Math.abs(x - width / (2f * scale)) > 2 || paneWidth - frameW > 2 * pointX
                || paneHeight - frameH > 12 * pointY || to > height * 0.08f / scale)
            return rejected("unaligned", "hole outside the centred top region or frame too small");
        if (top > 0) return candidate("floating", (from + to) / 2, across, to - from, scale);
        // #5884/#5894: near-square paths may be square-drawn drops. Only an
        // actual deep Region rectangle can try its midpoint. If that position
        // cannot fit the padded island, try the round end before using stock.
        if (rectangle && bottom - top > 1.75f * (right - left)) {
            Cutout window = candidate("deep window", (from + to) / 2, across, across, scale);
            if (window.spec != null) return window;
            Cutout end = candidate("round-end fallback", to - across / 2, across, across, scale);
            return end.spec == null ? window : end;
        }
        return candidate(rectangle ? "square-drawn drop" : "round end", to - across / 2, across, across, scale);
    }

    private static Cutout candidate(String kind, float centre, float width, float height, int scale) {
        String reason = null;
        double drawable = Math.floor(Math.min(36.67, 2 * (centre - 2)) * scale / 2) * 2 / scale;
        if (centre < 12 || centre > 36 || height <= 0 || height > drawable
                || centre - Math.max(28f, height + 4f) / 2 < 2f)
            reason = "padded island outside safe top region";
        return new Cutout(kind, reason, centre, width, height);
    }

    String spec() { return mode() + "@" + scale; }

    /** Snap an initial contact at the host rim to the corresponding edge of a 1:1 frame. */
    static float snapToHostRim(float y, int hostHeight, float top, float bottom, float band) {
        if (y >= hostHeight - band) return bottom;
        if (y <= band) return top;
        return y;
    }

    private static final class Args {
        boolean panel, display;
        String spec;
        int panelWidth, panelHeight;
    }

    private static int[] parsePanel(String spec) {
        if (spec == null) return null;
        int x = spec.indexOf('x');
        if (x <= 0) return null;
        try {
            int end = spec.indexOf('@', x + 1);
            String hs = end < 0 ? spec.substring(x + 1) : spec.substring(x + 1, end);
            int w = Integer.parseInt(spec.substring(0, x));
            int h = Integer.parseInt(hs);
            if (w < 320 || w > 4096 || h < 320 || h > 4096) return null;
            return new int[]{w, h};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Args scan(java.util.List<String> args) {
        Args found = new Args();
        // Read options as kernel/main.cpp does: up to the guest executable, each with its
        // values. A value that looks like an option (--only --panel) is not one.
        for (int i = 0; i < args.size();) {
            String option = args.get(i++);
            if (option == null || !option.startsWith("-")) break;
            int width = BootStats.optionWidth(option);
            if (width == 1) continue;
            if (i + width - 1 > args.size()) {
                if ("--phone-display".equals(option)) throw new IllegalArgumentException("Invalid --phone-display");
                break;
            }
            if (width > 2) {
                i += width - 1;
                continue;
            }
            String value = args.get(i++);
            if ("--panel".equals(option)) {
                found.panel = true;
                int[] p = parsePanel(value);
                if (p != null) { found.panelWidth = p[0]; found.panelHeight = p[1]; }
            } else if ("--phone-display".equals(option)) {
                found.display = true;
                found.spec = value;
            }
        }
        return found;
    }

    /** Whether args gives the screen's size as --panel, which leaves no PhoneDisplay to know it by. */
    static boolean panel(java.util.List<String> args) {
        return scan(args).panel;
    }

    /** Whether args carries a real --phone-display option before the guest executable. */
    static boolean overrides(java.util.List<String> args) {
        return scan(args).display;
    }

    private boolean matchesPanel(Args found) {
        return found.panelWidth > 0 && found.panelHeight > 0
                && found.panelWidth == width && found.panelHeight == height;
    }

    PhoneDisplay effective(java.util.List<String> args) {
        Args found = scan(args);
        if (!found.display) {
            if (!found.panel) return standard() ? null : this;
            // Explicit --panel: the boot command's panel stays authoritative for ikernel, but
            // GPU geometry and backing scale must still match it when it equals the selected
            // mode (upstream #1860 review follow-up). Otherwise keep the historical suppression.
            return matchesPanel(found) ? this : null;
        }
        for (int w : profile.widths) for (int s = 2; s <= 3; s++) {
            PhoneDisplay candidate = new PhoneDisplay(profile, w, s, false, 0, 0);
            if (candidate.spec().equals(found.spec)) return candidate;
            candidate = new PhoneDisplay(profile, w, s, false, shortSide, longSide);
            if (candidate.spec().equals(found.spec)) return candidate;
        }
        throw new IllegalArgumentException("Invalid --phone-display");
    }

    // MobileGestalt saves the scale from /chosen across boots, even when the panel
    // has changed. Drop just its generated cache before launchd starts any clients.
    static boolean refreshScale(java.io.File root, int previous, int scale) {
        if (previous == scale) return true;
        java.io.File cache = new java.io.File(root, "private/var/containers/Shared/SystemGroup/"
                + "systemgroup.com.apple.mobilegestaltcache/Library/Caches/com.apple.MobileGestalt.plist");
        return cache.delete() || !cache.exists();
    }

    boolean standard() {
        // Only D27's stock 390x844@3 is ikernel's built-in default when --phone-display is
        // omitted. D93's 402x874@3 still has to be passed explicitly: ikernel otherwise
        // boots with the D27 1170x2532 default, so the guest sees 390 pt on a 402 pt panel.
        return profile == D27 && width == profile.defaultPoints * 3 && height == profile.standardHeight();
    }
    String mode() { return width + "x" + height; }
}
