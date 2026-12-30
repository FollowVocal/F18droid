// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;

/** Host tests for Settings -> Display "Restore Display Defaults" (R116.10.6). */
public final class DisplayDefaultsTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static int getInt(String file, String key, int fallback) {
        Object value = Context.FILES.get(file).get(key);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    private static boolean getBool(String file, String key, boolean fallback) {
        Object value = Context.FILES.get(file).get(key);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    private static String getString(String file, String key, String fallback) {
        Object value = Context.FILES.get(file).get(key);
        return value instanceof String ? (String) value : fallback;
    }

    public static void main(String[] args) {
        check(PhoneDisplay.DEFAULT_WIDTH == 390, "PhoneDisplay original default width is 390");
        check(PhoneDisplay.AUTO == -1, "PhoneDisplay AUTO sentinel is -1");
        check(new PhoneDisplay(-1, PhoneDisplay.AUTO).points == PhoneDisplay.DEFAULT_WIDTH,
                "missing width falls back to PhoneDisplay.DEFAULT_WIDTH");

        // Each display mode change is restored to Auto.
        for (DisplayMode.Mode mode : DisplayMode.Mode.values()) {
            Context.resetForTest();
            Context c = new Context();
            DisplaySetting.save(c, mode);
            check(DisplaySetting.load(new Context()) == mode, "prepared saved mode " + mode);
            DisplayDefaults.restore(c);
            check(DisplaySetting.load(new Context()) == DisplayMode.Mode.AUTO,
                    "restore " + mode + " -> AUTO");
            check("auto".equals(getString(PhoneDisplay.PREFS, DisplaySetting.KEY, null)),
                    "display_mode stored as lower-case auto");
        }

        // Pixel-perfect on -> off.
        Context.resetForTest();
        Context c = new Context();
        c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(PhoneDisplay.PIXEL_PERFECT, true).apply();
        check(getBool(PhoneDisplay.PREFS, PhoneDisplay.PIXEL_PERFECT, false), "pixel-perfect prepared on");
        DisplayDefaults.restore(c);
        check(!getBool(PhoneDisplay.PREFS, PhoneDisplay.PIXEL_PERFECT, true),
                "pixel-perfect restored off");

        // Interface size 390 pt / 406 pt and other offered widths -> 390 pt.
        for (int width : new int[]{406, 460, 520, 346, 320}) {
            Context.resetForTest();
            Context widthContext = new Context();
            widthContext.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE).edit()
                    .putInt(PhoneDisplay.WIDTH, width).apply();
            DisplayDefaults.restore(widthContext);
            check(getInt(PhoneDisplay.PREFS, PhoneDisplay.WIDTH, -1) == 390,
                    "width " + width + " -> 390");
            check(new PhoneDisplay(getInt(PhoneDisplay.PREFS, PhoneDisplay.WIDTH, -1), 3).points == 390,
                    "restored width resolves to 390 points");
        }

        // Manual 2x / 3x quality -> AUTO, preserving the Battery Saver multiplier logic.
        for (int scale : new int[]{2, 3}) {
            Context.resetForTest();
            Context qualityContext = new Context();
            qualityContext.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE).edit()
                    .putInt(PhoneDisplay.SCALE, scale).apply();
            DisplayDefaults.restore(qualityContext);
            int restored = getInt(PhoneDisplay.PREFS, PhoneDisplay.SCALE, 0);
            check(restored == PhoneDisplay.AUTO, "scale " + scale + " -> AUTO");
            PhoneDisplay autoNormal = new PhoneDisplay(390, restored, false);
            PhoneDisplay autoSaving = new PhoneDisplay(390, restored, true);
            check(autoNormal.quality == PhoneDisplay.AUTO && autoNormal.scale == 3,
                    "AUTO uses 3x when Battery Saver is off");
            check(autoSaving.quality == PhoneDisplay.AUTO && autoSaving.scale == 2,
                    "AUTO uses 2x when Battery Saver is on");
        }

        // Unrelated preferences in the same file and in the panel file stay untouched.
        Context.resetForTest();
        Context unrelatedContext = new Context();
        unrelatedContext.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE).edit()
                .putString(DisplaySetting.KEY, "fill")
                .putInt(PhoneDisplay.WIDTH, 406)
                .putInt(PhoneDisplay.SCALE, 2)
                .putBoolean(PhoneDisplay.PIXEL_PERFECT, true)
                .putInt("boot-scale", 2)
                .putString("unrelated-display-note", "keep")
                .apply();
        unrelatedContext.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                .putBoolean("navigation-bar", true)
                .putBoolean("picture-in-picture", true)
                .putString("refresh_mode", "hz60")
                .putBoolean("theme_light_green", true)
                .putBoolean("show_ios_fps", true)
                .apply();
        unrelatedContext.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                .putBoolean("anime_icon", false).apply();

        DisplayDefaults.restore(unrelatedContext);
        check(getInt(PhoneDisplay.PREFS, "boot-scale", 0) == 2,
                "Kernel boot-scale preference untouched");
        check("keep".equals(getString(PhoneDisplay.PREFS, "unrelated-display-note", null)),
                "unrelated phone-display preference untouched");
        check(getBool("panel", "navigation-bar", false),
                "persistent navigation bar preference untouched");
        check(getBool("panel", "picture-in-picture", false), "PiP preference untouched");
        check("hz60".equals(getString("panel", "refresh_mode", null)), "refresh preference untouched");
        check(getBool("panel", "theme_light_green", false), "theme preference untouched");
        check(getBool("panel", "show_ios_fps", false), "FPS overlay preference untouched");
        check(!getBool("panel", "anime_icon", true), "UI icon preference untouched");
        check(!Context.FILES.containsKey("input_method") && !Context.FILES.containsKey("guest-exit"),
                "no new preference file created");

        // A fresh Context (process restart) still reads the restored defaults.
        Context restarted = new Context();
        check(DisplaySetting.load(restarted) == DisplayMode.Mode.AUTO,
                "restored mode survives app restart");
        check(restarted.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getInt(PhoneDisplay.WIDTH, -1) == 390, "restored width survives restart");
        check(restarted.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getInt(PhoneDisplay.SCALE, 0) == PhoneDisplay.AUTO, "restored AUTO survives restart");
        check(!restarted.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                .getBoolean(PhoneDisplay.PIXEL_PERFECT, true), "restored pixel-perfect off survives restart");

        // Repeated restores are idempotent and do not throw or invent keys.
        int beforeKeys = Context.FILES.get(PhoneDisplay.PREFS).size();
        for (int i = 0; i < 5; i++) DisplayDefaults.restore(restarted);
        check(Context.FILES.get(PhoneDisplay.PREFS).size() == beforeKeys,
                "repeated restore adds no preference keys");
        check(DisplaySetting.load(new Context()) == DisplayMode.Mode.AUTO, "repeated restore stays AUTO");
        check(getInt(PhoneDisplay.PREFS, PhoneDisplay.WIDTH, -1) == 390, "repeated restore stays 390");
        check(getInt(PhoneDisplay.PREFS, PhoneDisplay.SCALE, 0) == PhoneDisplay.AUTO,
                "repeated restore stays AUTO quality");
        check(!getBool(PhoneDisplay.PREFS, PhoneDisplay.PIXEL_PERFECT, true),
                "repeated restore stays pixel-perfect off");

        // No separate auto-width preference exists in this revision; restore must not invent one.
        check(!Context.FILES.get(PhoneDisplay.PREFS).containsKey("auto-width"),
                "no auto-width preference invented");

        // R118-D: D93 restores its profile default 402 pt, D27 keeps 390 pt.
        Device.setCurrentForTest(Device.IPHONE16PRO);
        Context.resetForTest();
        Context d93 = new Context();
        d93.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE).edit()
                .putInt(PhoneDisplay.WIDTH, 390).putInt(PhoneDisplay.SCALE, 2).apply();
        DisplayDefaults.restore(d93);
        check(getInt(PhoneDisplay.PREFS, PhoneDisplay.WIDTH, -1) == 402,
                "D93 display restore returns to 402 pt");
        check(getInt(PhoneDisplay.PREFS, PhoneDisplay.SCALE, 0) == PhoneDisplay.AUTO,
                "D93 display restore returns to AUTO scale");
        check(new PhoneDisplay(PhoneDisplay.D93, 402, PhoneDisplay.AUTO, false, 1206, 2622)
                .mode().equals("1206x2622"), "D93 restored 402 pt resolves native");
        Device.setCurrentForTest(Device.IOS18);
        Context.resetForTest();
        Context d27 = new Context();
        DisplayDefaults.restore(d27);
        check(getInt(PhoneDisplay.PREFS, PhoneDisplay.WIDTH, -1) == 390,
                "D27 display restore still returns to 390 pt");

        System.out.println("DisplayDefaultsTest: PASS checks=" + checks);
    }
}