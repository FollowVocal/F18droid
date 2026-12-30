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
        if (turns < 0 || turns > 3 || navigation < 0 || !Float.isFinite(left)
                || !Float.isFinite(top) || !Float.isFinite(right) || !Float.isFinite(bottom)
                || left < 0 || top < 0 || right > panelWidth || bottom > panelHeight
                || right <= left || bottom <= top) return null;
        if (turns > 0) {
            return cameraHole(width, height, scale, navigation, turns - 1, panelHeight, panelWidth,
                    panelHeight - bottom, left, panelHeight - top, right);
        }
        if (width <= 0 || height <= 0 || scale <= 0 || panelWidth <= 0 || panelHeight <= panelWidth) return null;
        int area = panelHeight - navigation;
        if (area <= 0) return null;
        float ratio = Math.min((float) panelWidth / width, (float) area / height);
        float point = scale * ratio;
        float frameW = width * ratio, frameH = height * ratio;
        if (frameH > area + 0.01f || panelWidth - frameW > 2 * point) return null;
        // F18 panels are taller than the matching iPhone aspect; allow the centred black seam
        // seen on D93 at its native 402 pt (29 px total, 4.7 pt each side) and 360 pt, while
        // still refusing a picture that stops well short of the panel.
        if (area - frameH > 12 * point) return null;
        float offX = Math.max(0, (panelWidth - frameW) / 2), offY = Math.max(0, (area - frameH) / 2);
        left -= offX; right -= offX; top -= offY; bottom -= offY;
        float across = right - left;
        if (top <= 0) top = bottom - across;
        if (across <= 0 || across > panelWidth * 0.3f || bottom <= top
                || bottom > panelHeight * 0.08f
                || Math.abs((left + right) / 2 - panelWidth / 2f) > 2 * point) return null;
        float centre = (top + bottom) / 2 / point;
        float heightPt = (bottom - top) / point;
        if (top <= 0 || centre < 12 || centre > 36 || across / point > 130
                || heightPt > 36.67f || Math.max(28f, heightPt + 4f) > 2f * (centre - 2f))
            return null;
        return String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f",
                centre, across / point, heightPt);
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
