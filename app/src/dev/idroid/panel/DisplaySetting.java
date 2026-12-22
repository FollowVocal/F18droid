// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;

/** Saves the display mode beside the other phone-display preferences. */
final class DisplaySetting {
    static final String KEY = "display_mode";

    static DisplayMode.Mode load(Context c) {
        String stored = c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getString(KEY, DisplayMode.Mode.AUTO.key());
        return DisplayMode.Mode.fromStored(stored);
    }

    static void save(Context c, DisplayMode.Mode mode) {
        DisplayMode.Mode saved = mode == null ? DisplayMode.Mode.AUTO : mode;
        c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, saved.key()).apply();
    }

    private DisplaySetting() {}
}