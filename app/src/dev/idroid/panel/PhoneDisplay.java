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
    static final int[] WIDTHS = {320, 346, 390, 406, 460, 520};
    private final int shortSide, longSide;
    final int points, quality, scale, width, height;

    PhoneDisplay(int requested, int quality) {
        this(requested, quality, false);
    }

    PhoneDisplay(int requested, int quality, boolean saving) {
        this(requested, quality, saving, 0, 0);
    }

    /**
     * Physical host sides are the panel's short and long sides (0 when unknown). Keeping the
     * selected iPhone width and backing scale while deriving the logical height from the host
     * aspect is upstream #1860: it lets tall Android screens use the iPhone layout without
     * stretching the guest framebuffer.
     */
    PhoneDisplay(int requested, int quality, boolean saving, int shortSide, int longSide) {
        this.shortSide = shortSide;
        this.longSide = longSide;
        int valid = DEFAULT_WIDTH;
        for (int w : WIDTHS) if (w == requested) valid = w;
        points = valid;
        this.quality = quality == AUTO || quality == 2 ? quality : 3;
        scale = this.quality == AUTO ? (saving ? 2 : 3) : this.quality;
        width = points * scale;
        // Round in points first so both backing scales have the same layout and even pixels.
        // Extend the iPhone layout on tall phones, up to 21:9. Keep the stock layout on
        // tablets, foldable inner displays and unusually long screens.
        float ratio = shortSide > 0 ? (float) longSide / shortSide : 0;
        if (ratio < 844f / 390 || ratio > 21f / 9) ratio = 844f / 390;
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
        for (int w : WIDTHS) for (int s = 2; s <= 3; s++) {
            PhoneDisplay candidate = new PhoneDisplay(w, s);
            if (candidate.spec().equals(found.spec)) return candidate;
            candidate = new PhoneDisplay(w, s, false, shortSide, longSide);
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

    boolean standard() { return width == 1170 && height == 2532; }
    String mode() { return width + "x" + height; }
}
