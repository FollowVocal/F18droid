// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * R117.8 camera enable/disable control.
 *
 * The user-visible switch stays in the existing "panel" SharedPreferences under
 * {@link CameraLink#ENABLED}. CameraLink observes the same key at runtime and gates every
 * capture path. {@link #BOOTED_ENABLED} records whether the guest camera provider was
 * registered at the last boot: if iOS started with the camera off, enabling it later needs a
 * guest restart because the provider/GPU device was deliberately not prepared for that boot.
 */
final class CameraControl {
    private CameraControl() {}

    static final String PREFS = "panel";
    /** Whether the camera provider was prepared on the last guest launch (default true for upgrades). */
    static final String BOOTED_ENABLED = "iphone_camera_boot_enabled";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) { return enabled(prefs(c)); }
    static boolean enabled(SharedPreferences p) { return p.getBoolean(CameraLink.ENABLED, true); }

    /** Persist the switch. Returns false if the commit failed, leaving the stored state unchanged. */
    static boolean setEnabled(Context c, boolean enabled) { return setEnabled(prefs(c), enabled); }
    static boolean setEnabled(SharedPreferences p, boolean enabled) {
        return p.edit().putBoolean(CameraLink.ENABLED, enabled).commit();
    }

    /** Called when a guest boot actually launches: whether prepareCamera ran for this boot. */
    static void recordBoot(Context c, boolean cameraPrepared) { recordBoot(prefs(c), cameraPrepared); }
    static void recordBoot(SharedPreferences p, boolean cameraPrepared) {
        p.edit().putBoolean(BOOTED_ENABLED, cameraPrepared).apply();
    }

    static boolean bootedWithCamera(Context c) { return bootedWithCamera(prefs(c)); }
    static boolean bootedWithCamera(SharedPreferences p) { return p.getBoolean(BOOTED_ENABLED, true); }

    /** Enabling after a camera-disabled boot cannot restore the guest provider without a restart. */
    static boolean restartNeededForEnable(Context c) { return restartNeededForEnable(prefs(c)); }
    static boolean restartNeededForEnable(SharedPreferences p) { return enabled(p) && !bootedWithCamera(p); }

    /** Short state for the settings page: what the switch actually does now. */
    static int state(Context c) { return state(prefs(c)); }
    static int state(SharedPreferences p) {
        if (!enabled(p)) return R.string.settings_camera_state_off;
        if (!bootedWithCamera(p)) return R.string.settings_camera_state_restart;
        return R.string.settings_camera_state_on;
    }
}
