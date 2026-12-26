// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Restores only the display preferences owned by Settings -> Display.
 *
 * <p>One SharedPreferences.Editor commits all four values atomically: display_mode=auto,
 * points to the PhoneDisplay default (390), scale=AUTO (so Battery Saver keeps choosing 2x
 * while normal boots choose 3x), and pixel-perfect=false. The navigation-bar preference in
 * the "panel" file, input settings, Guest data, shaders, wallpaper and GPU options are never
 * touched. This version has no separate auto-width preference to restore.
 */
final class DisplayDefaults {
    private DisplayDefaults() {}

    static void restore(Context c) {
        SharedPreferences prefs = c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE);
        // Profile-driven default: D27 restores 390 pt (historical), D93 restores its
        // native 402 pt. PhoneDisplay.DEFAULT_WIDTH stays the original D27 constant.
        int defaultPoints = Device.displayDefaultPoints(c);
        prefs.edit()
                .putString(DisplaySetting.KEY, DisplayMode.Mode.AUTO.key())
                .putInt(PhoneDisplay.WIDTH, defaultPoints)
                .putInt(PhoneDisplay.SCALE, PhoneDisplay.AUTO)
                .putBoolean(PhoneDisplay.PIXEL_PERFECT, false)
                .commit();
    }
}