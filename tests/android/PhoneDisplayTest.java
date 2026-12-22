// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.util.Arrays;
import java.util.Collections;

/** Host tests for PhoneDisplay geometry, #1860/#1896, option parsing and rim/touch helpers. */
public final class PhoneDisplayTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static void eq(String expected, PhoneDisplay d, String what) {
        String actual = expected.indexOf('@') >= 0 ? d.mode() + "@" + d.scale : d.mode();
        check(expected.equals(actual), what + " expected " + expected + " got " + actual);
    }

    public static void main(String[] args) throws Exception {
        // Legacy MobileGestalt cache refresh.
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("phone-scale");
        java.nio.file.Path cache = root.resolve("private/var/containers/Shared/SystemGroup/"
                + "systemgroup.com.apple.mobilegestaltcache/Library/Caches/com.apple.MobileGestalt.plist");
        try {
            java.nio.file.Files.createDirectories(cache.getParent());
            for (int from : new int[]{0, 2, 3}) for (int to : new int[]{2, 3}) {
                java.nio.file.Files.write(cache, new byte[]{1});
                if (!PhoneDisplay.refreshScale(root.toFile(), from, to)
                        || java.nio.file.Files.exists(cache) != (from == to))
                    throw new AssertionError(from + " -> " + to);
            }
        } finally {
            for (java.nio.file.Path p = cache; p.startsWith(root); p = p.getParent())
                java.nio.file.Files.deleteIfExists(p);
        }

        // WIDTHS are 5 -> 6 with #1896's 406 pt; stock layout is canonical 1170x2532.
        check(PhoneDisplay.WIDTHS.length == 6, "six widths");
        check(Arrays.equals(PhoneDisplay.WIDTHS, new int[]{320, 346, 390, 406, 460, 520}), "width list");
        check(new PhoneDisplay(-1, 0).standard(), "AUTO invalid width falls back to stock points");
        check(new PhoneDisplay(390, 3).standard(), "390@3 stock standard");
        eq("1170x2532", new PhoneDisplay(390, 3), "390@3 stock");
        eq("780x1688", new PhoneDisplay(390, 2), "390@2 stock");
        eq("1218x2634", new PhoneDisplay(406, 3), "406@3 stock");
        eq("812x1756", new PhoneDisplay(406, 2), "406@2 stock");

        PhoneDisplay stock = new PhoneDisplay(390, 3);
        check(stock.effective(Collections.emptyList()) == null, "stock suppressed without args");
        check(stock.effective(Arrays.asList("--phone-display", stock.spec(),
                "--phone-display", "780x1688@2")).mode().equals("780x1688"), "last phone-display wins");
        try {
            stock.effective(Arrays.asList("--phone-display", "123x456@2"));
            throw new AssertionError("invalid spec must throw");
        } catch (IllegalArgumentException expected) { }

        // #1860 physical host aspect: selected points and scale stay, height extends to 21:9.
        eq("1170x2532", new PhoneDisplay(390, 3, false, 1170, 2532), "19.5:9 stays stock");
        eq("1170x2604", new PhoneDisplay(390, 3, false, 1200, 2670), "1200x2670 tall 390@3");
        eq("780x1736", new PhoneDisplay(390, 2, false, 1200, 2670), "1200x2670 tall 390@2");
        int[] swapped = PhoneDisplay.usablePanel(2670, 1200, 0, 0, 0, false);
        check(swapped[0] == 1200 && swapped[1] == 2670, "usablePanel sorts physical sides");
        eq("1170x2604", new PhoneDisplay(390, 3, false, swapped[0], swapped[1]), "swapped physical sides");
        eq("1218x2706", new PhoneDisplay(406, 3, false, 1220, 2712), "upstream 406 tall case");
        eq("1170x2598", new PhoneDisplay(390, 3, false, 1080, 2400), "20:9 1080x2400");
        eq("1170x2730", new PhoneDisplay(390, 3, false, 1440, 3360), "21:9 1440x3360");
        eq("1170x2532", new PhoneDisplay(390, 3, false, 1080, 1920), "16:9 falls back stock");
        eq("1170x2532", new PhoneDisplay(390, 3, false, 1600, 2400), "tablet aspect falls back stock");
        eq("1170x2532", new PhoneDisplay(390, 3, false, 1200, 2801), "beyond 21:9 falls back stock");
        eq("1170x2730", new PhoneDisplay(390, 3, false, 1200, 2800), "exact 21:9 accepted");

        // #1860 battery saver/manual scale uses same host geometry.
        eq("1170x2604", new PhoneDisplay(390, 3, true, 1200, 2670), "manual 3x ignores saver");
        eq("780x1736", new PhoneDisplay(390, PhoneDisplay.AUTO, true, 1200, 2670), "saving AUTO picks 2x tall");
        eq("1170x2604", new PhoneDisplay(390, PhoneDisplay.AUTO, false, 1200, 2670), "AUTO picks 3x tall");

        // #1860 explicit phone-display override: both stock candidate and host-shaped candidate match.
        PhoneDisplay tall390 = new PhoneDisplay(390, 3, false, 1200, 2670);
        eq("1170x2604", tall390.effective(Arrays.asList("--phone-display", "1170x2604@3")), "tall override");
        eq("1170x2532", tall390.effective(Arrays.asList("--phone-display", "1170x2532@3")), "stock override on tall host");
        eq("1170x2604", tall390.effective(Collections.emptyList()), "tall non-standard needs generated arg");

        // #1860 review follow-up: explicit --panel matching selected manual mode keeps scale/GPU geometry.
        PhoneDisplay manual2 = new PhoneDisplay(390, 2);
        PhoneDisplay matched = manual2.effective(Arrays.asList("--panel", "780x1688@307"));
        check(matched != null, "matching explicit panel must not suppress manual mode");
        eq("780x1688@2", matched, "explicit panel preserves manual 2x scale and GPU mode");
        check(manual2.effective(Arrays.asList("--panel", "1170x2532@460")) == null,
                "different explicit panel keeps historical suppression");
        PhoneDisplay autoSaving = new PhoneDisplay(390, PhoneDisplay.AUTO, true);
        eq("780x1688@2", autoSaving.effective(Arrays.asList("--panel", "780x1688@307")),
                "matching explicit panel preserves AUTO-selected 2x");
        check(new PhoneDisplay(390, PhoneDisplay.AUTO, false).effective(
                Arrays.asList("--panel", "1170x2532@460")) != null,
                "matching explicit panel preserves AUTO-selected 3x");
        check(new PhoneDisplay(390, 3).effective(Arrays.asList("--panel", "780x1688@307")) == null,
                "mismatched stock panel suppressed");

        // #1860 option parsing mirrors kernel/main.cpp and stops at the guest executable.
        check(!PhoneDisplay.overrides(Arrays.asList("--only", "--phone-display", "1170x2532@3")),
                "--only value that looks like an option is not an option");
        check(!PhoneDisplay.overrides(Arrays.asList("--root", "x", "/sbin/launchd", "--phone-display", "1170x2532@3")),
                "options after guest executable are ignored");
        check(PhoneDisplay.overrides(Arrays.asList("--phone-display", "1170x2532@3")), "real override detected");
        check(!new PhoneDisplay(406, 3).effective(Arrays.asList("--only", "--panel", "x")).standard(),
                "--panel as --only value does not suppress non-stock mode");
        check(new PhoneDisplay(406, 3).effective(Arrays.asList("--only", "--panel", "x")) != null,
                "--panel as --only value leaves geometry alone");

        // #1860 review follow-up: persistent navigation bar subtracts its bottom inset before geometry.
        int[] full = PhoneDisplay.usablePanel(1200, 2670, 0, 0, 72, false);
        check(full[0] == 1200 && full[1] == 2670, "nav ignored when disabled");
        int[] usable = PhoneDisplay.usablePanel(1200, 2670, 0, 0, 72, true);
        check(usable[0] == 1200 && usable[1] == 2598, "nav bottom inset removed");
        PhoneDisplay navDisplay = new PhoneDisplay(390, 3, false, usable[0], usable[1]);
        check(navDisplay.standard(), "nav-aware 1200x2598 resolves to stock 1170x2532");
        check(navDisplay.effective(Collections.emptyList()) == null, "nav-aware stock suppresses extra arg");
        PhoneDisplay withoutNav = new PhoneDisplay(390, 3, false, 1200, 2670);
        check(!withoutNav.standard() && withoutNav.height == 2604, "without nav deduction tall layout expands");
        int[] unusable = PhoneDisplay.usablePanel(1200, 2670, 0, 0, 2670, true);
        check(unusable[0] == 1200 && unusable[1] == 2670, "absurd nav inset falls back to full panel");

        // #1896 rim snapping only moves contacts at the host rim, not contacts inside a 1:1 frame.
        check(PhoneDisplay.snapToHostRim(0f, 3120, 716f, 2404f, 9.84f) == 716f, "top rim -> frame top");
        check(PhoneDisplay.snapToHostRim(9.84f, 3120, 716f, 2404f, 9.84f) == 716f, "top band edge");
        check(PhoneDisplay.snapToHostRim(500f, 3120, 716f, 2404f, 9.84f) == 500f, "inside frame untouched");
        check(PhoneDisplay.snapToHostRim(2613f, 3120, 716f, 2404f, 9.84f) == 2613f, "2613 inside frame not snapped");
        check(PhoneDisplay.snapToHostRim(3110.16f, 3120, 716f, 2404f, 9.84f) == 2404f, "bottom rim -> frame bottom");
        check(PhoneDisplay.snapToHostRim(3120f, 3120, 716f, 2404f, 9.84f) == 2404f, "host bottom -> frame bottom");

        // Backing scale relation: 2x and 3x have the same logical even-point height.
        for (int w : PhoneDisplay.WIDTHS) {
            PhoneDisplay fast = new PhoneDisplay(w, 2), full3 = new PhoneDisplay(w, 3);
            check(fast.height * 3 == full3.height * 2 && fast.width * 3 == full3.width * 2
                    && full3.height % 2 == 0 && full3.width % 2 == 0, "scale relation " + w);
            for (boolean saving : new boolean[]{false, true}) {
                PhoneDisplay auto = new PhoneDisplay(w, PhoneDisplay.AUTO, saving);
                check(auto.quality == PhoneDisplay.AUTO, "AUTO quality kept " + w);
                check(auto.spec().equals((saving ? fast : full3).spec()), "AUTO scale " + auto.spec());
                if (!new PhoneDisplay(w, 3, saving).spec().equals(full3.spec())
                        || !new PhoneDisplay(w, 2, saving).spec().equals(fast.spec()))
                    throw new AssertionError("manual scale " + w);
                PhoneDisplay forced = saving ? full3 : fast;
                if (!auto.effective(Arrays.asList("--phone-display", forced.spec()))
                        .spec().equals(forced.spec())) throw new AssertionError("override " + w);
                PhoneDisplay panel = new PhoneDisplay(w, saving ? 2 : 3);
                check(auto.effective(Arrays.asList("--panel", panel.mode() + "@307")) != null,
                        "AUTO matching explicit panel " + w);
                check(auto.effective(Collections.emptyList()) == null
                                == panel.standard(), "standard only 390@3 stock");
            }
            for (PhoneDisplay p : new PhoneDisplay[]{fast, full3})
                System.out.println(p.mode() + "@" + p.scale);
        }
        System.out.println("PhoneDisplayTest: PASS checks=" + checks);
    }
}
