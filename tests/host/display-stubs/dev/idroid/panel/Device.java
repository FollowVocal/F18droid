// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;

/** Host-test stub: only the profile hooks DisplayDefaults needs; no Android framework. */
enum Device {
    IOS18, IPHONE16PRO;

    private static Device current = IOS18;

    static void setCurrentForTest(Device d) { current = d == null ? IOS18 : d; }
    static Device current(Context c) { return current; }

    PhoneDisplay.Profile displayProfile() {
        return this == IPHONE16PRO ? PhoneDisplay.D93 : PhoneDisplay.D27;
    }

    static int displayDefaultPoints(Context c) {
        return current(c).displayProfile().defaultPoints;
    }
}
