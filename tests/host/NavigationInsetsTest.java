// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** Host tests for persistent navigation-bar inset resolution and fallbacks (R116.10.6). */
public final class NavigationInsetsTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static int[] nav(int left, int right, int bottom) {
        return new int[]{left, right, bottom};
    }

    private static final int[] ZERO = nav(0, 0, 0);

    private static void eq(int[] expected, int[] actual, String what) {
        check(expected[0] == actual[0] && expected[1] == actual[1] && expected[2] == actual[2],
                what + " expected " + expected[0] + "," + expected[1] + "," + expected[2]
                        + " got " + actual[0] + "," + actual[1] + "," + actual[2]);
    }

    public static void main(String[] args) {
        final int W = 1272, H = 2772;

        // Navigation Bar OFF: every candidate ignored, never deduct anything.
        eq(ZERO, NavigationInsets.resolve(false, nav(0, 0, 56), nav(0, 0, 56),
                nav(0, 0, 56), nav(0, 0, 56), W, H), "OFF ignores live/fallback insets");
        eq(ZERO, NavigationInsets.resolve(false, nav(10, 20, 72), nav(10, 20, 72),
                nav(10, 20, 72), nav(10, 20, 72), W, H), "OFF ignores side insets");

        // Navigation Bar ON: live bottom insets 0, 56 and 72.
        eq(ZERO, NavigationInsets.resolve(true, ZERO, ZERO, ZERO, ZERO, W, H),
                "ON with all-zero insets stays full screen");
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, nav(0, 0, 56), ZERO, ZERO, ZERO, W, H),
                "ON bottom 56");
        eq(nav(0, 0, 72), NavigationInsets.resolve(true, nav(0, 0, 72), ZERO, ZERO, ZERO, W, H),
                "ON bottom 72");

        // Left/right insets, including tablet/landscape style panes.
        eq(nav(36, 48, 56), NavigationInsets.resolve(true, nav(36, 48, 56), ZERO, ZERO, ZERO, W, H),
                "ON left/right/bottom insets");
        eq(nav(120, 0, 0), NavigationInsets.resolve(true, nav(120, 0, 0), ZERO, ZERO, ZERO, W, H),
                "ON left inset only");
        eq(nav(0, 120, 0), NavigationInsets.resolve(true, nav(0, 120, 0), ZERO, ZERO, ZERO, W, H),
                "ON right inset only");

        // ColorOS 17 DEV-A shape: visible insets are zero, frame ignoring visibility is 56.
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, ZERO, nav(0, 0, 56), ZERO, ZERO, W, H),
                "zero live -> ignoringVisibility 56");
        eq(nav(0, 0, 72), NavigationInsets.resolve(true, ZERO, nav(0, 0, 72), ZERO, ZERO, W, H),
                "zero live -> ignoringVisibility 72");
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, ZERO, nav(0, 0, 56), nav(0, 0, 72), ZERO, W, H),
                "frame beats stale cache");
        eq(nav(12, 18, 56), NavigationInsets.resolve(true, ZERO, nav(12, 18, 56), ZERO, ZERO, W, H),
                "fallback keeps left/right/bottom together");

        // Cache agrees with live or serves as fallback; never summed or deducted twice.
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, nav(0, 0, 56), nav(0, 0, 56),
                nav(0, 0, 56), nav(0, 0, 56), W, H),
                "cache and live identical -> single inset, no double deduction");
        eq(nav(0, 0, 72), NavigationInsets.resolve(true, nav(0, 0, 72), nav(0, 0, 56),
                nav(0, 0, 56), ZERO, W, H), "live authoritative over cache");
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, ZERO, ZERO, nav(0, 0, 56), ZERO, W, H),
                "zero live/frame -> valid cache fallback");
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, ZERO, ZERO, ZERO, nav(0, 0, 56), W, H),
                "last resort mandatory gesture inset");

        // Invalid insets are discarded instead of corrupting the pane.
        eq(ZERO, NavigationInsets.resolve(true, nav(-1, 0, 56), ZERO, ZERO, ZERO, W, H),
                "negative live invalid -> zero when no fallback");
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, nav(-1, 0, 56), nav(0, 0, 56), ZERO, ZERO, W, H),
                "invalid live falls to valid frame");
        eq(ZERO, NavigationInsets.resolve(true, nav(0, 0, H), ZERO, ZERO, ZERO, W, H),
                "bottom inset >= height invalid");
        eq(ZERO, NavigationInsets.resolve(true, nav(W, 0, 0), ZERO, ZERO, ZERO, W, H),
                "left inset >= width invalid");
        eq(ZERO, NavigationInsets.resolve(true, nav(700, 600, 0), ZERO, ZERO, ZERO, W, H),
                "left + right >= width invalid");
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, nav(700, 600, 56), nav(0, 0, 56), ZERO, ZERO, W, H),
                "invalid live falls back to valid frame");

        // Stale cache from another orientation/size is rejected.
        eq(ZERO, NavigationInsets.resolve(true, ZERO, ZERO, nav(0, 0, 300), ZERO, 600, 300),
                "stale cached bottom >= current height rejected");
        eq(ZERO, NavigationInsets.resolve(true, ZERO, ZERO, nav(1272, 0, 0), ZERO, W, H),
                "stale cached left >= current width rejected");
        eq(nav(0, 0, 56), NavigationInsets.resolve(true, ZERO, ZERO, nav(0, 0, 300),
                nav(0, 0, 56), 600, 300), "stale cache falls to gesture inset");
        eq(ZERO, NavigationInsets.resolve(true, ZERO, ZERO, nav(0, 0, -5), ZERO, W, H),
                "negative cache rejected");

        eq(ZERO, NavigationInsets.resolve(true, ZERO, ZERO, ZERO, ZERO, W, H),
                "all candidates zero -> zero");

        // Pane rectangle = window minus resolved padding, applied once.
        int[] p56 = NavigationInsets.pane(W, H, 0, 0, 56);
        check(p56[0] == 0 && p56[1] == 0 && p56[2] == W && p56[3] == 2716,
                "pane 1272x2772 minus bottom 56");
        int[] p72 = NavigationInsets.pane(W, H, 0, 0, 72);
        check(p72[0] == 0 && p72[1] == 0 && p72[2] == W && p72[3] == 2700,
                "pane 1272x2772 minus bottom 72");
        int[] p0 = NavigationInsets.pane(W, H, 0, 0, 0);
        check(p0[0] == 0 && p0[1] == 0 && p0[2] == W && p0[3] == H, "pane full when inset 0");
        int[] pSides = NavigationInsets.pane(W, H, 36, 48, 56);
        check(pSides[0] == 36 && pSides[1] == 0 && pSides[2] == 1224 && pSides[3] == 2716,
                "pane subtracts left/right/bottom once");
        check(NavigationInsets.pane(0, H, 0, 0, 56)[2] == 0, "zero window gives empty pane");

        System.out.println("NavigationInsetsTest: PASS checks=" + checks);
    }
}