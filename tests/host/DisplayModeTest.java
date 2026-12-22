// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Host test for the R116.10.1 display-mode arithmetic and offline layout simulation.
 * Compiled directly against app/src/dev/idroid/panel/DisplayMode.java (no Android classes).
 */
public final class DisplayModeTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static void near(double a, double b, double eps, String what) {
        check(Math.abs(a - b) <= eps, what + " expected " + b + " got " + a);
    }

    private static float aspect(DisplayMode.Rect r) {
        return r.width() / (float) r.height();
    }

    private static DisplayMode.Rect place(DisplayMode.Mode mode, int vw, int vh, int gw, int gh) {
        return DisplayMode.layout(mode, vw, vh, gw / (float) gh, gw, gh);
    }

    private static void checkFit(String name, int vw, int vh, int gw, int gh) {
        float ga = gw / (float) gh;
        DisplayMode.Rect auto = place(DisplayMode.Mode.AUTO, vw, vh, gw, gh);
        DisplayMode.Rect fit = place(DisplayMode.Mode.FIT, vw, vh, gw, gh);
        check(auto.left == fit.left && auto.top == fit.top && auto.right == fit.right && auto.bottom == fit.bottom,
                name + ": AUTO must equal FIT");
        check(fit.left >= 0 && fit.top >= 0 && fit.right <= vw && fit.bottom <= vh, name + ": FIT inside view");
        check(fit.left <= (vw - fit.right) + 1 && (vw - fit.right) <= fit.left + 1, name + ": FIT centered x");
        check(fit.top <= (vh - fit.bottom) + 1 && (vh - fit.bottom) <= fit.top + 1, name + ": FIT centered y");
        check(Math.abs(aspect(fit) - ga) < 0.002f, name + ": FIT keeps aspect");
        check(fit.width() == vw || fit.height() == vh, name + ": FIT touches one view edge");
    }

    private static void checkFill(String name, int vw, int vh, int gw, int gh) {
        float ga = gw / (float) gh;
        DisplayMode.Rect fill = place(DisplayMode.Mode.FILL, vw, vh, gw, gh);
        check(fill.left <= 0 && fill.top <= 0 && fill.right >= vw && fill.bottom >= vh, name + ": FILL covers view");
        check(Math.abs(aspect(fill) - ga) < 0.003f, name + ": FILL keeps aspect, never stretches");
        DisplayMode.Rect visible = DisplayMode.visible(fill, vw, vh);
        check(visible.left == 0 && visible.top == 0 && visible.right == vw && visible.bottom == vh,
                name + ": FILL visible part is the whole view");
        check(fill.width() == vw || fill.height() == vh, name + ": FILL touches one view edge");
    }

    private static void checkNative(String name, int vw, int vh, int gw, int gh) {
        DisplayMode.Rect nat = place(DisplayMode.Mode.NATIVE, vw, vh, gw, gh);
        DisplayMode.Rect fit = place(DisplayMode.Mode.FIT, vw, vh, gw, gh);
        float ga = gw / (float) gh;
        if (gw <= vw && gh <= vh) {
            check(nat.width() == gw && nat.height() == gh, name + ": NATIVE is exactly 1:1");
            check(Math.abs(nat.left - (vw - gw) / 2f) <= 1f && Math.abs(nat.top - (vh - gh) / 2f) <= 1f,
                    name + ": NATIVE centered");
        } else {
            check(nat.left == fit.left && nat.top == fit.top && nat.right == fit.right && nat.bottom == fit.bottom,
                    name + ": NATIVE falls back to FIT when guest is larger");
        }
        check(Math.abs(aspect(nat) - ga) < 0.002f, name + ": NATIVE keeps aspect");
    }

    private static void checkLegacyDefault(String name, int vw, int vh, int gw, int gh) {
        float aspect = gw / (float) gh;
        float w = Math.min(vw, vh * aspect), h = w / aspect;
        float left = (vw - w) / 2, top = (vh - h) / 2;
        int l = Math.round(left), t = Math.round(top);
        int r = Math.round(left + w), b = Math.round(top + h);
        if (w <= vw) { l = Math.max(0, l); r = Math.min(vw, r); }
        if (h <= vh) { t = Math.max(0, t); b = Math.min(vh, b); }
        DisplayMode.Rect auto = place(DisplayMode.Mode.AUTO, vw, vh, gw, gh);
        check(auto.left == l && auto.top == t && auto.right == r && auto.bottom == b,
                name + ": AUTO must match the historical FIT arithmetic");
    }

    private static void checkVisible() {
        DisplayMode.Rect p = new DisplayMode.Rect(-20, -10, 120, 230);
        DisplayMode.Rect v = DisplayMode.visible(p, 100, 200);
        check(v.left == 0 && v.top == 0 && v.right == 100 && v.bottom == 200, "visible intersection");
        DisplayMode.Rect inside = new DisplayMode.Rect(10, 20, 50, 80);
        DisplayMode.Rect iv = DisplayMode.visible(inside, 100, 200);
        check(iv.left == 10 && iv.top == 20 && iv.right == 50 && iv.bottom == 80, "visible inside unchanged");
    }

    private static void checkStoredMode() {
        check(DisplayMode.Mode.fromStored(null) == DisplayMode.Mode.AUTO, "missing stored mode -> AUTO");
        check(DisplayMode.Mode.fromStored("") == DisplayMode.Mode.AUTO, "empty stored mode -> AUTO");
        check(DisplayMode.Mode.fromStored("garbage") == DisplayMode.Mode.AUTO, "garbage -> AUTO");
        check(DisplayMode.Mode.fromStored("auto") == DisplayMode.Mode.AUTO, "auto parse");
        check(DisplayMode.Mode.fromStored("FIT") == DisplayMode.Mode.FIT, "fit parse");
        check(DisplayMode.Mode.fromStored(" fill ") == DisplayMode.Mode.FILL, "fill parse");
        check(DisplayMode.Mode.fromStored("Native") == DisplayMode.Mode.NATIVE, "native parse");
        check(DisplayMode.Mode.FILL.key().equals("fill"), "fill key");
    }

    private static void checkTouchMapping() {
        DisplayMode.Rect fit = DisplayMode.layout(DisplayMode.Mode.FIT, 1080, 2400, 1170f / 2532f, 1170, 2532);
        near(DisplayMode.normalizedX(fit, 540), 0.5, 1e-6, "FIT center x");
        near(DisplayMode.normalizedY(fit, 1200), 0.5, 1e-3, "FIT center y");
        check(DisplayMode.normalizedY(fit, 0) == 0f, "FIT top letterbox clamps to top");
        check(DisplayMode.normalizedY(fit, 2399) == 1f, "FIT bottom letterbox clamps to bottom");
        DisplayMode.Rect fill = DisplayMode.layout(DisplayMode.Mode.FILL, 1080, 2400, 1170f / 2532f, 1170, 2532);
        float leftEdge = DisplayMode.normalizedX(fill, 0f);
        float rightEdge = DisplayMode.normalizedX(fill, 1079f);
        check(leftEdge > 0f && leftEdge < 0.05f, "FILL visible left edge maps into cropped guest");
        check(rightEdge < 1f && rightEdge > 0.95f, "FILL visible right edge maps into cropped guest");
        near(DisplayMode.normalizedX(fill, 540f), 0.5, 1e-3, "FILL visible center maps to guest center");
        DisplayMode.Rect nat = DisplayMode.layout(DisplayMode.Mode.NATIVE, 1440, 3120, 1170f / 2532f, 1170, 2532);
        near(DisplayMode.normalizedX(nat, 135f + 585f), 0.5, 1e-6, "NATIVE center x");
        near(DisplayMode.normalizedY(nat, 294f + 1266f), 0.5, 1e-6, "NATIVE center y");
        check(DisplayMode.normalizedX(nat, 0f) == 0f, "NATIVE side bar clamps to left");
    }

    private static void printSamples() {
        String[] names = {"16:9", "19.5:9", "20:9", "21:9"};
        int[][] screens = {{1080, 1920}, {1170, 2532}, {1080, 2400}, {1440, 3360}};
        for (int i = 0; i < screens.length; i++) {
            for (DisplayMode.Mode mode : DisplayMode.Mode.values()) {
                DisplayMode.Rect r = place(mode, screens[i][0], screens[i][1], 1170, 2532);
                System.out.println(String.format(java.util.Locale.ROOT,
                        "sample %s screen=%dx%d mode=%s rect=%d,%d,%d,%d (%dx%d)",
                        names[i], screens[i][0], screens[i][1], mode, r.left, r.top, r.right, r.bottom,
                        r.width(), r.height()));
            }
        }
    }


    private static DisplayMode.Rect layoutInView(DisplayMode.Mode mode, int vw, int vh,
                                                 int gw, int gh, boolean pixelPerfect) {
        if (pixelPerfect && gw > 0 && gh > 0 && gw <= vw && gh <= vh) {
            int l = Math.round((vw - gw) / 2f), t = Math.round((vh - gh) / 2f);
            return new DisplayMode.Rect(l, t, l + gw, t + gh);
        }
        DisplayMode.Rect r = DisplayMode.layout(mode, vw, vh, gw / (float) gh, gw, gh);
        if (DisplayMode.hairlineSnap(mode, vw, vh, gw / (float) gh, gw, gh)) {
            r = new DisplayMode.Rect(0, 0, vw, vh);
        }
        return r;
    }

    private static void checkHairline() {
        // #1860: 1200x2670 host yields guest 1170x2604; fit leaves <2 px, upstream snaps to full view.
        PhoneDisplay d = new PhoneDisplay(390, 3, false, 1200, 2670);
        check(d.mode().equals("1170x2604"), "host-derived guest dimensions");
        DisplayMode.Rect fit = layoutInView(DisplayMode.Mode.FIT, 1200, 2670, d.width, d.height, false);
        check(fit.left == 0 && fit.top == 0 && fit.right == 1200 && fit.bottom == 2670,
                "hairline compensation fills 1200x2670 view");
        log("hairline 1200x2670 FIT -> " + fit.left + "," + fit.top + "," + fit.right + "," + fit.bottom);
        DisplayMode.Rect auto = layoutInView(DisplayMode.Mode.AUTO, 1200, 2670, d.width, d.height, false);
        check(auto.left == fit.left && auto.right == fit.right && auto.bottom == fit.bottom,
                "AUTO uses same hairline rectangle");
        // FILL is never snapped and still preserves guest aspect by cropping.
        DisplayMode.Rect fill = layoutInView(DisplayMode.Mode.FILL, 1200, 2670, d.width, d.height, false);
        check(!DisplayMode.hairlineSnap(DisplayMode.Mode.FILL, 1200, 2670, d.width / (float) d.height,
                d.width, d.height), "FILL never hairline-snapped");
        check(fill.left <= 0 && fill.top <= 0 && fill.right >= 1200 && fill.bottom >= 2670,
                "FILL still covers view");
        // 1:1 NATIVE is never stretched by hairline snap.
        check(!DisplayMode.hairlineSnap(DisplayMode.Mode.NATIVE, 1200, 2670,
                d.width / (float) d.height, d.width, d.height), "NATIVE 1:1 never snapped");
        DisplayMode.Rect nat = layoutInView(DisplayMode.Mode.NATIVE, 1200, 2670, d.width, d.height, false);
        check(nat.width() == 1170 && nat.height() == 2604, "NATIVE retains guest pixels");
        // #1896 pixel-perfect is 1:1 centered, distinct from DisplayMode.NATIVE only by preference.
        DisplayMode.Rect pp = layoutInView(DisplayMode.Mode.FILL, 1440, 3120, 1080, 1688, true);
        check(pp.left == 180 && pp.top == 716 && pp.right == 1260 && pp.bottom == 2404,
                "pixel-perfect centers 1080x1688 in 1440x3120");
        // When a 1:1 frame does not fit, pixel-perfect falls back to the selected display mode.
        DisplayMode.Rect ppFallback = layoutInView(DisplayMode.Mode.FIT, 1080, 1920, 1170, 2532, true);
        DisplayMode.Rect normalFit = layoutInView(DisplayMode.Mode.FIT, 1080, 1920, 1170, 2532, false);
        check(ppFallback.left == normalFit.left && ppFallback.bottom == normalFit.bottom,
                "pixel-perfect falls back to fit when guest larger");
        // 20:9 1080x2400 host: guest 1170x2598 -> full view under auto/fit, native crops? guest > view so fit.
        PhoneDisplay d20 = new PhoneDisplay(390, 3, false, 1080, 2400);
        DisplayMode.Rect s20 = layoutInView(DisplayMode.Mode.AUTO, 1080, 2400, d20.width, d20.height, false);
        check(s20.left == 0 && s20.top == 0 && s20.right == 1080 && s20.bottom == 2400,
                "20:9 1080x2400 hairline full view");
        // 21:9 1440x3360 host: guest 1170x2730 exactly matches ratio -> full view.
        PhoneDisplay d21 = new PhoneDisplay(390, 3, false, 1440, 3360);
        check(d21.mode().equals("1170x2730"), "21:9 guest geometry");
        DisplayMode.Rect s21 = layoutInView(DisplayMode.Mode.FIT, 1440, 3360, d21.width, d21.height, false);
        check(s21.left == 0 && s21.top == 0 && s21.right == 1440 && s21.bottom == 3360,
                "21:9 fit full view");
        DisplayMode.Rect n21 = layoutInView(DisplayMode.Mode.NATIVE, 1440, 3360, d21.width, d21.height, false);
        check(n21.width() == 1170 && n21.height() == 2730 && n21.left == 135 && n21.top == 315,
                "21:9 native centered 1:1");
        // 19.5:9 1170x2532 stock stays exact.
        DisplayMode.Rect stock = layoutInView(DisplayMode.Mode.AUTO, 1170, 2532, 1170, 2532, false);
        check(stock.right == 1170 && stock.bottom == 2532, "stock 19.5:9 exact");
        // 16:9 1080x1920 guest stays stock -> bars remain (not hairline: > width/320).
        DisplayMode.Rect wide = layoutInView(DisplayMode.Mode.FIT, 1080, 1920, 1170, 2532, false);
        check(wide.left > 0 && wide.right < 1080, "16:9 preserves black bars");
        check(!DisplayMode.hairlineSnap(DisplayMode.Mode.FIT, 1080, 1920, 1170f / 2532f, 1170, 2532),
                "16:9 not snapped");
        // 1170x2532 and 1440x3360 host panel aspect boundaries (1080x2340 19.5:9 too).
        PhoneDisplay d2340 = new PhoneDisplay(390, 3, false, 1080, 2340);
        DisplayMode.Rect s2340 = layoutInView(DisplayMode.Mode.AUTO, 1080, 2340, d2340.width, d2340.height, false);
        check(s2340.left == 0 && s2340.top == 0 && s2340.right == 1080 && s2340.bottom == 2340,
                "19.5:9 1080x2340 hairline full view");
        // Guest height boundaries: stock aspect exactly, just over, 21:9 exactly, just over.
        PhoneDisplay low = new PhoneDisplay(390, 3, false, 390, 844);
        check(low.mode().equals("1170x2532"), "exact stock aspect");
        PhoneDisplay over = new PhoneDisplay(390, 3, false, 390, 845);
        check(over.mode().equals("1170x2538"), "one pixel over stock aspect rounds even points");
        PhoneDisplay top = new PhoneDisplay(390, 3, false, 9, 21);
        check(top.mode().equals("1170x2730"), "exact 21:9");
        PhoneDisplay beyond = new PhoneDisplay(390, 3, false, 9, 22);
        check(beyond.mode().equals("1170x2532"), "beyond 21:9 falls back stock");
        // Persistent Navigation Bar regression: usable pane is 1200x2598 (72 px bottom inset).
        PhoneDisplay nav = new PhoneDisplay(390, 3, false, 1200, 2598);
        check(nav.standard(), "nav-aware 1200x2598 uses stock guest geometry");
        DisplayMode.Rect navView = layoutInView(DisplayMode.Mode.AUTO, 1200, 2598, nav.width, nav.height, false);
        check(navView.left == 0 && navView.top == 0 && navView.right == 1200 && navView.bottom == 2598,
                "nav-aware layout fills pane without side margins");
        PhoneDisplay noNav = new PhoneDisplay(390, 3, false, 1200, 2670);
        DisplayMode.Rect oldPane = DisplayMode.layout(DisplayMode.Mode.AUTO, 1200, 2598,
                noNav.width / (float) noNav.height, noNav.width, noNav.height);
        check(oldPane.left > 0 && oldPane.right < 1200, "old full-height geometry leaves side bars in nav pane");
        log("nav pane old=" + oldPane.left + "," + oldPane.top + "," + oldPane.right + "," + oldPane.bottom
                + " fixed=" + navView.left + "," + navView.top + "," + navView.right + "," + navView.bottom);
        // Surface recreation: full integrated layout is deterministic for every mode.
        for (DisplayMode.Mode mode : DisplayMode.Mode.values()) {
            DisplayMode.Rect a = layoutInView(mode, 1200, 2670, 1170, 2604, false);
            DisplayMode.Rect b = layoutInView(mode, 1200, 2670, 1170, 2604, false);
            check(a.left == b.left && a.top == b.top && a.right == b.right && a.bottom == b.bottom,
                    "surface recreation deterministic " + mode);
        }
        // Guest restart at another backing scale and host aspect: new guest pixels used.
        DisplayMode.Rect restart2x = layoutInView(DisplayMode.Mode.NATIVE, 1200, 2670, 780, 1736, false);
        check(restart2x.width() == 780 && restart2x.height() == 1736, "restart 2x uses 780x1736");
        DisplayMode.Rect restart3x = layoutInView(DisplayMode.Mode.NATIVE, 1200, 2670, 1170, 2604, false);
        check(restart3x.width() == 1170 && restart3x.height() == 2604, "restart 3x uses 1170x2604");
    }

    private static void log(String s) { System.out.println("DisplayModeTest: " + s); }

    public static void main(String[] args) {
        checkStoredMode();
        checkVisible();
        checkTouchMapping();

        int[][] screens = {
                {720, 1280}, {1080, 1920}, {1080, 2340}, {1080, 2400}, {1440, 2560},
                {1440, 3120}, {1170, 2532}, {1080, 2520}, {1280, 720}, {2400, 1080}
        };
        int[][] guests = {
                {1170, 2532}, {780, 1688}, {960, 2075}, {1380, 2993}, {1560, 3386},
                {1040, 2254}, {1170, 2080}, {1170, 2457}, {1170, 2632}
        };
        int cases = 0;
        for (int[] screen : screens) {
            for (int[] guest : guests) {
                String name = screen[0] + "x" + screen[1] + " <- " + guest[0] + "x" + guest[1];
                checkFit(name, screen[0], screen[1], guest[0], guest[1]);
                checkLegacyDefault(name, screen[0], screen[1], guest[0], guest[1]);
                checkFill(name, screen[0], screen[1], guest[0], guest[1]);
                checkNative(name, screen[0], screen[1], guest[0], guest[1]);
                cases++;
            }
        }
        System.out.println("DisplayModeTest: matrix cases=" + cases + " checks=" + checks);

        // Named acceptance shapes: 16:9, 19.5:9, 20:9, 21:9.
        checkFit("16:9", 1080, 1920, 1170, 2532);
        checkFit("19.5:9", 1170, 2532, 1170, 2532);
        checkFit("20:9", 1080, 2400, 1170, 2532);
        checkFit("21:9", 1440, 3360, 1170, 2532);
        checkFill("16:9", 1080, 1920, 1170, 2532);
        checkFill("19.5:9", 1170, 2532, 1170, 2532);
        checkFill("20:9", 1080, 2400, 1170, 2532);
        checkFill("21:9", 1440, 3360, 1170, 2532);

        // Surface recreation: the same inputs always yield the same rectangle, and the stored
        // mode is stateless (recomputed after SurfaceHolder.surfaceDestroyed/Created).
        DisplayMode.Rect a = DisplayMode.layout(DisplayMode.Mode.FILL, 1080, 2400, 1170f / 2532f, 1170, 2532);
        DisplayMode.Rect b = DisplayMode.layout(DisplayMode.Mode.FILL, 1080, 2400, 1170f / 2532f, 1170, 2532);
        check(a.left == b.left && a.top == b.top && a.right == b.right && a.bottom == b.bottom,
                "surface recreation recomputes identically");

        // Guest restart at another backing scale: NATIVE 1:1 must use the new guest panel size.
        DisplayMode.Rect nat2x = DisplayMode.layout(DisplayMode.Mode.NATIVE, 1440, 3120, 780f / 1688f, 780, 1688);
        check(nat2x.width() == 780 && nat2x.height() == 1688, "guest restart 2x NATIVE uses new panel pixels");
        DisplayMode.Rect nat3x = DisplayMode.layout(DisplayMode.Mode.NATIVE, 1440, 3120, 1170f / 2532f, 1170, 2532);
        check(nat3x.width() == 1170 && nat3x.height() == 2532, "guest restart 3x NATIVE uses new panel pixels");

        // Orientation: portrait vs landscape dimensions.
        checkFit("portrait", 1080, 2400, 1170, 2532);
        checkFit("landscape", 2400, 1080, 1170, 2532);
        near(place(DisplayMode.Mode.FIT, 2400, 1080, 1170, 2532).height(), 1080, 1, "landscape FIT height");
        checkFill("landscape", 2400, 1080, 1170, 2532);

        checkHairline();
        System.out.println("DisplayModeTest: PASS checks=" + checks);
        printSamples();
    }
}