// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure-policy resolution for the persistent Android navigation bar insets.
 *
 * <p>Some ROMs (ColorOS 17 in gesture navigation reported by DEV-A) expose a visible
 * transparent navigation-bar window with a real frame inset, but deliver zero
 * {@code WindowInsets.Type.navigationBars()} to an edge-to-edge activity. The visible insets
 * stay authoritative when they are usable; otherwise the frame insets (ignoring visibility),
 * the last valid cached values and finally the mandatory system-gesture inset are fallbacks.
 * Every candidate is validated against the current window before use, so stale values from
 * another size or orientation are discarded instead of being deducted again.
 */
final class NavigationInsets {
    static final int[] NONE = {0, 0, 0};

    private NavigationInsets() {}

    static boolean valid(int left, int right, int bottom, int width, int height) {
        if (left < 0 || right < 0 || bottom < 0) return false;
        if (width > 0 && (long) left + right >= width) return false;
        if (height > 0 && bottom >= height) return false;
        return true;
    }

    private static int[] firstValid(int[][] candidates, int width, int height) {
        for (int[] c : candidates) {
            if (c == null || c.length < 3) continue;
            if (!valid(c[0], c[1], c[2], width, height)) continue;
            if (c[0] == 0 && c[1] == 0 && c[2] == 0) continue;
            return new int[]{c[0], c[1], c[2]};
        }
        return new int[]{0, 0, 0};
    }

    /**
     * Resolves navigation-bar insets in priority order:
     * visible insets, insets ignoring visibility, cached insets, mandatory gesture insets.
     * Disabled persistent navigation always resolves to zero and never deducts anything.
     */
    static int[] resolve(boolean keepNav, int[] live, int[] ignoringVisibility,
                         int[] cached, int[] gesture, int width, int height) {
        if (!keepNav) return new int[]{0, 0, 0};
        return firstValid(new int[][]{live, ignoringVisibility, cached, gesture}, width, height);
    }

    /**
     * The PanelView pane inside the window after applying the resolved navigation-bar insets.
     * Coordinates are the local window's pixels, as the panel container pads them.
     */
    static int[] pane(int windowWidth, int windowHeight, int left, int right, int bottom) {
        if (windowWidth <= 0 || windowHeight <= 0) return new int[]{0, 0, 0, 0};
        int l = Math.max(0, Math.min(left, windowWidth));
        int r = Math.max(l, windowWidth - Math.max(0, right));
        int b = Math.max(0, windowHeight - Math.max(0, bottom));
        return new int[]{l, 0, r, b};
    }
}