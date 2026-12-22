// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;

/** Host test for DisplaySetting persistence and restoration across Context instances. */
public final class DisplaySettingTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        Context.resetForTest();
        Context first = new Context();
        check(DisplaySetting.load(first) == DisplayMode.Mode.AUTO, "default mode is AUTO");

        DisplaySetting.save(first, DisplayMode.Mode.FILL);
        check(DisplaySetting.load(first) == DisplayMode.Mode.FILL, "saved FILL loads back");
        check("fill".equals(Context.FILES.get(PhoneDisplay.PREFS).get(DisplaySetting.KEY)),
                "stored as lowercase in the existing phone-display file");

        Context afterRestart = new Context();
        check(DisplaySetting.load(afterRestart) == DisplayMode.Mode.FILL,
                "mode restored by a fresh Context (process restart)");

        DisplaySetting.save(afterRestart, DisplayMode.Mode.NATIVE);
        check(DisplaySetting.load(new Context()) == DisplayMode.Mode.NATIVE, "NATIVE restored");
        DisplaySetting.save(afterRestart, null);
        check(DisplaySetting.load(new Context()) == DisplayMode.Mode.AUTO, "null save restores AUTO");

        Context.FILES.get(PhoneDisplay.PREFS).put(DisplaySetting.KEY, "not-a-mode");
        check(DisplaySetting.load(new Context()) == DisplayMode.Mode.AUTO, "unknown stored value -> AUTO");

        System.out.println("DisplaySettingTest: PASS checks=" + checks);
    }
}