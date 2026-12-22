// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;

/** Host layout/touch/state regressions for persistent navigation bar and Display Defaults (R116.10.6). */
public final class NavigationLayoutTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static int[] nav(int l, int r, int b) {
        return new int[]{l, r, b};
    }

    private static final int[] ZERO = nav(0, 0, 0);
    private static final int W = 1272, H = 2772;

    private static int[] resolveOnDevice(int[] live, int[] frame, int[] cache, int[] gesture) {
        return NavigationInsets.resolve(true, live, frame, cache, gesture, W, H);
    }

    private static PhoneDisplay guest(int points, int quality, boolean saving, int[] usable) {
        return new PhoneDisplay(points, quality, saving, usable[0], usable[1]);
    }

    private static DisplayMode.Rect place(DisplayMode.Mode mode, boolean pixelPerfect,
                                          int viewWidth, int viewHeight,
                                          int guestWidth, int guestHeight) {
        float aspect = (float) guestWidth / guestHeight;
        if (pixelPerfect && guestWidth <= viewWidth && guestHeight <= viewHeight) {
            int left = Math.round((viewWidth - guestWidth) / 2f);
            int top = Math.round((viewHeight - guestHeight) / 2f);
            return new DisplayMode.Rect(left, top, left + guestWidth, top + guestHeight);
        }
        DisplayMode.Rect placed = DisplayMode.layout(mode, viewWidth, viewHeight, aspect,
                guestWidth, guestHeight);
        if (DisplayMode.hairlineSnap(mode, viewWidth, viewHeight, aspect, guestWidth, guestHeight)) {
            placed = new DisplayMode.Rect(0, 0, viewWidth, viewHeight);
        }
        return placed;
    }

    private static void checkProportional(DisplayMode.Rect r, int gw, int gh, String what) {
        double sx = r.width() / (double) gw;
        double sy = r.height() / (double) gh;
        check(Math.abs(sx - sy) <= 1.0 / Math.min(gw, gh) + 1e-9 || Math.abs(r.width() / (double) r.height() - gw / (double) gh) < 0.004,
                what + " preserves guest aspect s=" + sx + "/" + sy);
    }

    public static void main(String[] args) {
        // ---- Persistent Navigation Bar ON on DEV-A (OPPO PMX110 1272x2772, ColorOS 17) ----
        // WindowReports a 56 px frame, but the visible navigationBars() inset is zero.
        int[] devA = resolveOnDevice(ZERO, nav(0, 0, 56), ZERO, ZERO);
        check(devA[0] == 0 && devA[1] == 0 && devA[2] == 56, "DEV-A zero visible inset -> 56 frame");
        int[] pane = NavigationInsets.pane(W, H, devA[0], devA[1], devA[2]);
        check(pane[0] == 0 && pane[1] == 0 && pane[2] == W && pane[3] == 2716,
                "DEV-A PanelView pane shrinks to 1272x2716");
        check(pane[3] == 2716, "navigation inset is not deducted twice in the pane");
        int[] usable = PhoneDisplay.usablePanel(W, H, devA[0], devA[1], devA[2], true);
        check(usable[0] == 1272 && usable[1] == 2716, "DEV-A usable panel is 1272x2716");
        check(usable[1] == pane[3], "guest geometry base matches PanelView pane height");
        PhoneDisplay devAGuest = guest(390, PhoneDisplay.AUTO, false, usable);
        check(devAGuest.width == 1170 && devAGuest.height == 2532,
                "DEV-A guest with nav uses standard 1170x2532");
        DisplayMode.Rect auto = place(DisplayMode.Mode.AUTO, false, W, 2716,
                devAGuest.width, devAGuest.height);
        check(auto.height() <= 2716 && auto.top >= 0 && auto.bottom <= 2716,
                "AUTO layer stays inside the 2716 px pane");
        checkProportional(auto, 1170, 2532, "DEV-A AUTO");
        int globalBottom = pane[1] + auto.bottom;
        check(globalBottom <= 2716, "layer does not enter the 56 px navigation bar strip");
        check(globalBottom != H, "layer is no longer the full 2772 px window");

        // ---- Navigation Bar OFF keeps the historical fullscreen path (#1860/#1896) ----
        int[] off = NavigationInsets.resolve(false, ZERO, nav(0, 0, 56), ZERO, ZERO, W, H);
        check(off[0] == 0 && off[1] == 0 && off[2] == 0, "nav OFF resolves zero");
        int[] offPane = NavigationInsets.pane(W, H, off[0], off[1], off[2]);
        check(offPane[2] == W && offPane[3] == H, "nav OFF pane full screen");
        int[] offUsable = PhoneDisplay.usablePanel(W, H, off[0], off[1], off[2], false);
        check(offUsable[0] == 1272 && offUsable[1] == 2772, "nav OFF usable panel full physical");
        PhoneDisplay offGuest = guest(390, PhoneDisplay.AUTO, false, offUsable);
        check(offGuest.width == 1170 && offGuest.height == 2550,
                "nav OFF keeps existing tall 1170x2550 guest");
        DisplayMode.Rect offRect = place(DisplayMode.Mode.AUTO, false, W, H,
                offGuest.width, offGuest.height);
        check(offRect.left == 0 && offRect.top == 0 && offRect.right == W && offRect.bottom == H,
                "nav OFF AUTO stays full 1272x2772");

        // ---- bottom inset 0 with navigation bar enabled ----
        int[] zero = resolveOnDevice(ZERO, ZERO, ZERO, ZERO);
        int[] zeroPane = NavigationInsets.pane(W, H, zero[0], zero[1], zero[2]);
        check(zeroPane[2] == W && zeroPane[3] == H, "ON with bottom inset 0 stays full height");
        int[] zeroUsable = PhoneDisplay.usablePanel(W, H, 0, 0, 0, true);
        check(zeroUsable[0] == 1272 && zeroUsable[1] == 2772, "bottom 0 usable full physical");

        // ---- bottom inset 72 ----
        int[] b72 = resolveOnDevice(ZERO, nav(0, 0, 72), ZERO, ZERO);
        check(b72[2] == 72, "bottom inset 72 resolved");
        int[] pane72 = NavigationInsets.pane(W, H, b72[0], b72[1], b72[2]);
        check(pane72[3] == 2700, "bottom 72 pane height 2700");
        int[] usable72 = PhoneDisplay.usablePanel(W, H, 0, 0, 72, true);
        check(usable72[0] == 1272 && usable72[1] == 2700, "bottom 72 usable 1272x2700");
        PhoneDisplay guest72 = guest(390, PhoneDisplay.AUTO, false, usable72);
        DisplayMode.Rect r72 = place(DisplayMode.Mode.AUTO, false, 1272, 2700,
                guest72.width, guest72.height);
        check(r72.bottom <= 2700 && r72.top >= 0, "bottom 72 layer inside pane");
        checkProportional(r72, guest72.width, guest72.height, "bottom 72 AUTO");

        // #1860 regression: 1200x2670 with bottom 72 -> 1200x2598 full pane, no side margins.
        int[] usable1860 = PhoneDisplay.usablePanel(1200, 2670, 0, 0, 72, true);
        check(usable1860[0] == 1200 && usable1860[1] == 2598, "#1860 usable panel 1200x2598");
        PhoneDisplay guest1860 = guest(390, 3, false, usable1860);
        check(guest1860.width == 1170 && guest1860.height == 2532, "#1860 guest standard 1170x2532");
        DisplayMode.Rect rect1860 = place(DisplayMode.Mode.AUTO, false, 1200, 2598,
                guest1860.width, guest1860.height);
        check(rect1860.left == 0 && rect1860.top == 0 && rect1860.right == 1200
                && rect1860.bottom == 2598, "#1860 AUTO still fills 1200x2598 after hairline snap");

        // ---- left/right insets + touch normalization basis ----
        int[] sides = resolveOnDevice(ZERO, nav(36, 48, 56), ZERO, ZERO);
        check(sides[0] == 36 && sides[1] == 48 && sides[2] == 56, "left/right/bottom resolved");
        int[] paneSides = NavigationInsets.pane(W, H, sides[0], sides[1], sides[2]);
        check(paneSides[0] == 36 && paneSides[2] == 1224 && paneSides[3] == 2716,
                "left/right/bottom pane 36..1224, height 2716");
        int[] usableSides = PhoneDisplay.usablePanel(W, H, sides[0], sides[1], sides[2], true);
        check(usableSides[0] == 1188 && usableSides[1] == 2716, "left/right usable 1188x2716");
        int paneWidth = paneSides[2] - paneSides[0], paneHeight = paneSides[3];
        PhoneDisplay sidesGuest = guest(390, 3, false, usableSides);
        DisplayMode.Rect sidesRect = place(DisplayMode.Mode.AUTO, false, paneWidth, paneHeight,
                sidesGuest.width, sidesGuest.height);
        check(sidesRect.left >= 0 && sidesRect.right <= paneWidth
                && sidesRect.top >= 0 && sidesRect.bottom <= paneHeight, "side-inset layer inside pane");
        // A global touch maps into PanelView-local coordinates by removing the root padding.
        float globalX = 36 + sidesRect.left + sidesRect.width() * 0.25f;
        float localX = globalX - paneSides[0];
        check(Math.abs(DisplayMode.normalizedX(sidesRect, localX) - 0.25f) < 1e-4f,
                "touch X normalized in PanelView-local coordinates");
        check(DisplayMode.normalizedX(sidesRect, globalX) > 0.25f,
                "normalizing with un-padded global X would be wrong");
        float localBottomY = sidesRect.bottom;
        float globalBottomY = paneSides[1] + localBottomY;
        check(DisplayMode.normalizedY(sidesRect, localBottomY) == 1f,
                "pane bottom touch maps to guest bottom");
        check(DisplayMode.normalizedY(sidesRect, globalBottomY) == 1f,
                "pane top is 0 so global and local Y agree here");
        check(DisplayMode.normalizedY(sidesRect, paneHeight) == 1f,
                "normalization uses pane height, not full 2772 window");

        // ---- all modes and pixel-perfect remain proportional inside the padded pane ----
        int paneW = W, paneH = 2716;
        int gw = devAGuest.width, gh = devAGuest.height;
        for (DisplayMode.Mode mode : DisplayMode.Mode.values()) {
            DisplayMode.Rect r = place(mode, false, paneW, paneH, gw, gh);
            checkProportional(r, gw, gh, "mode " + mode);
            if (mode == DisplayMode.Mode.FILL) {
                check(r.width() >= paneW && r.height() >= paneH, "FILL covers pane " + mode);
                DisplayMode.Rect visible = DisplayMode.visible(r, paneW, paneH);
                check(visible.width() == paneW && visible.height() == paneH,
                        "FILL visible rect fills pane without stretch");
            } else {
                check(r.left >= 0 && r.top >= 0 && r.right <= paneW && r.bottom <= paneH,
                        "mode " + mode + " contained in pane");
            }
        }
        DisplayMode.Rect native1 = place(DisplayMode.Mode.NATIVE, false, paneW, paneH, gw, gh);
        check(native1.width() == gw && native1.height() == gh,
                "NATIVE uses 1:1 when guest fits padded pane");
        check(native1.left == Math.round((paneW - gw) / 2f)
                && native1.top == Math.round((paneH - gh) / 2f), "NATIVE centered in padded pane");
        DisplayMode.Rect pp = place(DisplayMode.Mode.AUTO, true, paneW, paneH, gw, gh);
        check(pp.width() == gw && pp.height() == gh, "pixel-perfect 1:1 in padded pane");
        check(pp.bottom <= paneH, "pixel-perfect stays above navigation bar");
        // Pixel-perfect guest larger than pane falls back to proportional scaling.
        DisplayMode.Rect ppSmall = place(DisplayMode.Mode.AUTO, true, 1000, 2000, gw, gh);
        checkProportional(ppSmall, gw, gh, "pixel-perfect fallback");

        // ---- cache matches / stale cache / surface rebuild / guest restart ----
        // Cache equal to live resolves once (not 2x).
        int[] agree = resolveOnDevice(nav(0, 0, 56), nav(0, 0, 56), nav(0, 0, 56), ZERO);
        check(agree[2] == 56, "live and cached agree -> single 56");
        // Stale cache from another window height is rejected, gesture is used.
        int[] staleCache = NavigationInsets.resolve(true, ZERO, ZERO, nav(0, 0, 300),
                nav(0, 0, 56), 600, 300);
        check(staleCache[2] == 56, "stale cache rejected -> gesture 56");
        // Surface rebuild: layout twice is deterministic, and resize applies the new pane.
        DisplayMode.Rect rebuilt1 = place(DisplayMode.Mode.AUTO, false, W, 2716, gw, gh);
        DisplayMode.Rect rebuilt2 = place(DisplayMode.Mode.AUTO, false, W, 2716, gw, gh);
        check(rebuilt1.left == rebuilt2.left && rebuilt1.top == rebuilt2.top
                && rebuilt1.right == rebuilt2.right && rebuilt1.bottom == rebuilt2.bottom,
                "surface rebuild yields identical rectangle");
        // Guest restart with new width/scale picks the new framebuffer inside the same pane.
        int[] restartedUsable = PhoneDisplay.usablePanel(W, H, 0, 0, 56, true);
        PhoneDisplay restartedGuest = guest(406, 2, false, restartedUsable);
        check(restartedGuest.width == 812 && restartedGuest.height == 1756,
                "guest restart 406pt@2x framebuffer is 812x1756");
        DisplayMode.Rect restartedRect = place(DisplayMode.Mode.AUTO, false, paneW, paneH,
                restartedGuest.width, restartedGuest.height);
        check(restartedRect.left >= 0 && restartedRect.top >= 0
                && restartedRect.right <= paneW && restartedRect.bottom <= paneH,
                "restarted guest layer fits padded pane");
        checkProportional(restartedRect, restartedGuest.width, restartedGuest.height,
                "restarted guest layer");

        // ---- Display Defaults restore leaves navigation bar and layout intact ----
        Context.resetForTest();
        Context c = new Context();
        c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE).edit()
                .putString(DisplaySetting.KEY, "fill")
                .putInt(PhoneDisplay.WIDTH, 406)
                .putInt(PhoneDisplay.SCALE, 2)
                .putBoolean(PhoneDisplay.PIXEL_PERFECT, true)
                .apply();
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                .putBoolean("navigation-bar", true).apply();
        PhoneDisplay before = guest(406, 2, false, restartedUsable);
        check(before.width == 812 && before.height == 1756, "before restore 406@2x guest");
        DisplayDefaults.restore(c);
        check(c.getSharedPreferences("panel", Context.MODE_PRIVATE)
                .getBoolean("navigation-bar", false), "restore keeps navigation bar ON");
        check(DisplaySetting.load(c) == DisplayMode.Mode.AUTO, "restore sets mode AUTO");
        check(c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getInt(PhoneDisplay.WIDTH, 0) == 390, "restore sets 390 pt");
        check(c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getInt(PhoneDisplay.SCALE, 0) == PhoneDisplay.AUTO, "restore sets AUTO quality");
        check(!c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getBoolean(PhoneDisplay.PIXEL_PERFECT, true), "restore turns pixel-perfect off");
        int restoredPoints = c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getInt(PhoneDisplay.WIDTH, 390);
        int restoredScale = c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getInt(PhoneDisplay.SCALE, PhoneDisplay.AUTO);
        int[] restoredUsable = PhoneDisplay.usablePanel(W, H, devA[0], devA[1], devA[2], true);
        PhoneDisplay after = guest(restoredPoints, restoredScale, false, restoredUsable);
        check(after.width == 1170 && after.height == 2532,
                "restored guest after next boot is standard 1170x2532");
        // pixelPerfect was restored off, so use false here regardless of the old variable.
        DisplayMode.Rect afterRect = place(DisplaySetting.load(c), false, paneW, paneH,
                after.width, after.height);
        check(afterRect.height() <= paneH, "restored AUTO layout inside padded pane");

        System.out.println("NavigationLayoutTest: PASS checks=" + checks);
    }
}