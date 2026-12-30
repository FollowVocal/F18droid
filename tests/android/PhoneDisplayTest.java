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
        cameraHole();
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

        // R118.4-6 adds optional 360 pt: 320/346/360/390/406/460/520; stock 1170x2532.
        check(PhoneDisplay.WIDTHS.length == 7, "seven widths");
        check(Arrays.equals(PhoneDisplay.WIDTHS, new int[]{320, 346, 360, 390, 406, 460, 520}), "width list");
        eq("1080x2340", new PhoneDisplay(360, 3), "360@3 stock");
        eq("720x1560", new PhoneDisplay(360, 2), "360@2 stock");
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
        // R118-D: D93 hardware profile adds native 402 pt (1206x2622 @3x) and keeps D27 intact.
        check(PhoneDisplay.profileForModel("iPhone14,7") == PhoneDisplay.D27, "D27 profile lookup");
        check(PhoneDisplay.profileForModel("iPhone17,1") == PhoneDisplay.D93, "D93 profile lookup");
        check(PhoneDisplay.profileForModel("iPhone99,1") == PhoneDisplay.D27, "unknown profile keeps D27");
        check(PhoneDisplay.D93.defaultPoints == 402, "D93 default 402 pt");
        check(Arrays.equals(PhoneDisplay.D93.widths,
                new int[]{320, 346, 360, 390, 402, 406, 460, 520}), "D93 width list includes 360/402");
        check(PhoneDisplay.D27.defaultPoints == 390 && PhoneDisplay.D27.widths.length == 7,
                "D27 default 390 and optional 360 width");
        check(new PhoneDisplay(PhoneDisplay.D93, 360, 3, false, 1256, 2760).points == 360,
                "D93 optional 360 pt accepted");
        PhoneDisplay d93 = new PhoneDisplay(PhoneDisplay.D93, -1, 3, false, 0, 0);
        check(d93.points == 402 && d93.mode().equals("1206x2622") && d93.scale == 3,
                "D93 default resolves 402@3 1206x2622");
        PhoneDisplay d93Host = new PhoneDisplay(PhoneDisplay.D93, 402, 3, false, 1206, 2622);
        check(d93Host.mode().equals("1206x2622"), "D93 host 1206x2622");
        check(!d93Host.standard() && d93Host.effective(Collections.emptyList()) == d93Host,
                "D93 native 402 is not ikernel's built-in 390 default and must be passed as --phone-display");
        PhoneDisplay d93Fast = new PhoneDisplay(PhoneDisplay.D93, 402, 2, false, 1206, 2622);
        check(d93Fast.mode().equals("804x1748") && d93Fast.scale == 2, "D93 402@2 native");
        PhoneDisplay d93AutoSaving = new PhoneDisplay(PhoneDisplay.D93, 402, PhoneDisplay.AUTO, true, 1206, 2622);
        check(d93AutoSaving.spec().equals("804x1748@2"), "D93 AUTO saving picks 2x");
        PhoneDisplay d93Auto = new PhoneDisplay(PhoneDisplay.D93, 402, PhoneDisplay.AUTO, false, 1206, 2622);
        check(d93Auto.spec().equals("1206x2622@3"), "D93 AUTO normal picks 3x");
        check(d93Host.effective(Arrays.asList("--phone-display", "1206x2622@3"))
                .spec().equals("1206x2622@3"), "D93 explicit native override");
        PhoneDisplay d93Tall = new PhoneDisplay(PhoneDisplay.D93, 402, 3, false, 1206, 2796);
        check(d93Tall.effective(Arrays.asList("--phone-display", "1206x2796@3"))
                .mode().equals("1206x2796"), "D93 tall within 21:9 override");
        check(new PhoneDisplay(PhoneDisplay.D93, 390, 3, false, 0, 0).mode().equals("1170x2544"),
                "D93 explicit 390 pt follows D93 native aspect");
        check(d93Host.effective(Arrays.asList("--panel", "1206x2622@460")) != null,
                "D93 matching explicit panel keeps geometry");
        try {
            d93Host.effective(Arrays.asList("--phone-display", "1206x2616@3"));
            throw new AssertionError("D93 shorter than native must throw");
        } catch (IllegalArgumentException expected) { }

        System.out.println("PhoneDisplayTest: PASS checks=" + checks);
    }

    private static PhoneDisplay.Cutout sample(String label, int w, int h, int scale,
            int turns, int pw, int ph, float l, float t, float r, float b, boolean rect,
            int nav, DisplayMode.Mode mode, boolean pixels) {
        PhoneDisplay.Cutout c = PhoneDisplay.cutout(w, h, scale, 0, 0, nav, turns, pw, ph,
                l, t, r, b, rect, mode, pixels);
        System.out.printf(java.util.Locale.ROOT,
                "%s bounds=(%.2f,%.2f,%.2f,%.2f) realRect=%b kind=%s centre=%.2f size=%.2fx%.2f top=%.2f safeTop>=2 fallback=%s%n",
                label, l, t, r, b, rect, c.kind, c.centre, c.width, c.height, c.clearance, c.reason);
        return c;
    }

    private static void cutoutMatrix() {
        DisplayMode.Mode fit = DisplayMode.Mode.FIT;
        check(sample("D27 wide notch", 1080,2400,3,0,1080,2400,300,0,780,90,true,0,fit,false)
                .kind.equals("notch"), "wide D27 notch is rejected by D93 classifier");
        check(sample("circle",1080,2400,3,0,1080,2400,504,30,576,102,false,0,fit,false)
                .spec.equals("22.00,24.00,24.00"), "floating circle");
        check(sample("teardrop",1080,2400,3,0,1080,2400,504,0,576,120,false,0,fit,false)
                .spec.equals("28.00,24.00,24.00"), "teardrop round end");
        check(sample("deep window",1170,2544,3,0,1200,2608,566,0,634,144,true,0,fit,false)
                .kind.equals("deep window"), "actual rectangle uses window");
        check(sample("bounding rect only",1170,2544,3,0,1200,2608,566,0,634,144,false,0,fit,false)
                .kind.equals("round end"), "bounding rect cannot be a window");
        check(sample("unsafe midpoint",1080,2400,3,0,1080,2400,518,0,562,84,true,0,fit,false)
                .kind.equals("round-end fallback"), "unsafe window midpoint falls back to the round end");
        PhoneDisplay realme = new PhoneDisplay(390,3,false,1264,2780);
        PhoneDisplay.Cutout square = sample("GT7 Pro square-drawn drop",realme.width,realme.height,3,0,
                1264,2780,574,0,690,140,true,0,fit,false);
        check(square.spec != null && square.kind.equals("square-drawn drop"), "near-square #5884");
        check(square.spec.equals(sample("square rotated 90",realme.width,realme.height,3,1,
                2780,1264,0,574,140,690,true,0,fit,false).spec), "rotate 90");
        check(square.spec.equals(sample("square rotated 180",realme.width,realme.height,3,2,
                1264,2780,574,2640,690,2780,true,0,fit,false).spec), "rotate 180");
        check(square.spec.equals(sample("square rotated 270",realme.width,realme.height,3,3,
                2780,1264,2640,574,2780,690,true,0,fit,false).spec), "rotate 270");
        check(sample("padded exact fit",1080,2400,3,0,1080,2400,497,12,583,98,false,0,fit,false)
                .spec != null, "exact safe top");
        check(sample("one px above",1080,2400,3,0,1080,2400,497,11,583,97,false,0,fit,false)
                .spec == null, "reject one px outside");
        check(sample("small pinned",1080,2400,3,0,1080,2400,522,24,558,60,false,0,fit,false)
                .spec == null, "reject undersized top");
        check(sample("oversized",1080,2400,3,0,1080,2400,495,12,585,126,true,0,fit,false)
                .spec == null, "reject oversized");
        check(sample("near 12pt letterbox",1080,2366,3,0,1080,2400,504,53,576,125,false,0,fit,false)
                .spec != null, "keep short black edges");
        check(sample("over 12pt letterbox",1080,2362,3,0,1080,2400,504,53,576,125,false,0,fit,false)
                .spec == null, "reject large black edges");
        check(sample("nonfinite",1080,2400,3,0,1080,2400,Float.NaN,53,576,125,false,0,fit,false)
                .spec == null, "no nonfinite coordinates");
        check(sample("out of bounds",1080,2400,3,0,1080,2400,504,-1,576,125,false,0,fit,false)
                .spec == null, "outside physical panel");
        check(sample("zero",0,2400,3,0,1080,2400,504,53,576,125,false,0,fit,false).spec == null, "no zero dimensions");

        for (int scale : new int[]{2, 3}) {
            PhoneDisplay d27 = new PhoneDisplay(PhoneDisplay.D27,390,scale,false,0,0);
            check(d27.width == 390 * scale && d27.height == 844 * scale, "D27 native raster");
            for (DisplayMode.Mode mode : DisplayMode.Mode.values()) {
                DisplayMode.Rect frame = DisplayMode.placement(mode,false,1256,2736,
                        (float) d27.width / d27.height,d27.width,d27.height);
                check(Math.abs(DisplayMode.normalizedX(frame,628) - 0.5f) < 0.001f,
                        "D27 three-way alignment with nav");
                System.out.printf("D27 390pt %dx %s nav=24 frame=%d,%d,%d,%d cutout=disabled by Guest model gate%n",
                        scale,mode,frame.left,frame.top,frame.right,frame.bottom);
            }
        }

        for (int points : PhoneDisplay.D93.widths) for (int scale : new int[]{2, 3}) {
            PhoneDisplay display = new PhoneDisplay(PhoneDisplay.D93, points, scale, false, 1256, 2760);
            for (int nav : new int[]{0, 24}) for (DisplayMode.Mode mode : DisplayMode.Mode.values()) {
                for (boolean pixels : new boolean[]{false, true}) {
                    DisplayMode.Rect frame = DisplayMode.placement(mode, pixels, 1256,2760 - nav,
                            (float) display.width / display.height, display.width, display.height);
                    check(Math.abs(DisplayMode.normalizedX(frame, 628) - 0.5f) < 0.001,
                            "viewport and touch share centre");
                    PhoneDisplay.Cutout c = PhoneDisplay.cutout(display.width,display.height,scale,
                            0,0,nav,0,1256,2760,590,0,666,140,false,mode,pixels);
                    PhoneDisplay.Cutout runtime = PhoneDisplay.cutoutAtFrame(display.width,
                            display.height,scale,1256,2760-nav,frame.left,frame.top,
                            frame.right,frame.bottom,590,0,666,140,false);
                    check(java.util.Objects.equals(c.spec, runtime.spec),
                            "runtime cutout matches boot layout for " + mode + " pixels=" + pixels + " nav=" + nav);
                    check(c.spec != null || runtime.spec == null, "runtime keeps rejection fallback");
                    if (c.spec != null) {
                        double guestY = 140 - c.height / 2 * frame.height() / display.height * scale;
                        check(Math.abs(DisplayMode.normalizedY(frame, (float) guestY)
                                * display.height / scale - c.centre) < 0.01f
                                && c.clearance >= 2, "cutout and touch use identical vertical viewport");
                    }
                    if (points == 402) System.out.printf("D93 %dpt %dx %s pixels=%b nav=%d frame=%d,%d,%d,%d cutout=%s fallback=%s%n",
                            points,scale,mode,pixels,nav,frame.left,frame.top,frame.right,frame.bottom,c.spec,c.reason);
                }
            }
        }
    }

    private static void cameraHole() {
        cutoutMatrix();
        // Upstream 6e6ef80 cases (the hole is projected into guest points, the circular end
        // clamped when Android reports only a rectangle reaching the top edge).
        String exact = PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 503.5f, 29.5f, 576, 102);
        String scaled = PhoneDisplay.cameraHole(1170, 2600, 3, 0, 0, 1080, 2400, 503.5f, 29.5f, 576, 102);
        check("21.92,24.17,24.17".equals(exact), "Pixel 8 hole " + exact);
        check("23.74,26.18,26.18".equals(scaled), "scaled hole " + scaled);
        String edge = PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 503.5f, 0, 576, 102);
        String two = PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 420, 30, 660, 105);
        check("21.92,24.17,24.17".equals(edge), "edge-only hole " + edge);
        check("22.50,80.00,25.00".equals(two), "two-camera hole " + two);
        String left = PhoneDisplay.cameraHole(1080, 2400, 3, 0, 1, 2400, 1080, 29.5f, 504, 102, 576.5f);
        String down = PhoneDisplay.cameraHole(1080, 2400, 3, 0, 2, 1080, 2400, 504, 2298, 576.5f, 2370.5f);
        String over = PhoneDisplay.cameraHole(1080, 2400, 3, 0, 3, 2400, 1080, 2298, 503.5f, 2370.5f, 576);
        check(exact.equals(left) && exact.equals(down) && exact.equals(over), "rotated camera hole");
        check(PhoneDisplay.panel(java.util.Arrays.asList("--panel", "1080x2340"))
                && !PhoneDisplay.panel(java.util.Arrays.asList("--phone-display", "1080x2340@3")),
                "the screen's size as --panel");
        String above = PhoneDisplay.cameraHole(1170, 2544, 3, 63, 0, 1080, 2410, 504, 30, 576, 102);
        String beside = PhoneDisplay.cameraHole(1170, 2544, 3, 63, 1, 2410, 1080, 30, 504, 102, 576);
        String narrow = PhoneDisplay.cameraHole(1170, 2532, 3, 63, 0, 1080, 2392, 504, 30, 576, 102);
        check("23.85,26.00,26.01".equals(above) && above.equals(beside)
                && "23.92,26.10,26.09".equals(narrow)
                && PhoneDisplay.cameraHole(1170, 2544, 3, 0, 0, 1080, 2410, 504, 30, 576, 102) == null,
                "camera hole above the bar " + above + " " + beside + " " + narrow);
        check(PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 509, 30, 581, 102) != null
                && PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 511, 30, 583, 102) == null
                && PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 566, 30, 614, 78) == null,
                "a camera hole beside the middle");
        check(PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 0, 0, 0, 0) == null
                && PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 300, 0, 780, 90) == null
                && PhoneDisplay.cameraHole(1080, 2400, 3, 0, 0, 1080, 2400, 60, 30, 130, 100) == null
                && PhoneDisplay.cameraHole(1080, 2336, 3, 0, 0, 1080, 2400, 503.5f, 29.5f, 576, 102) == null
                && PhoneDisplay.cameraHole(1170, 2532, 3, 0, 0, 1600, 2400, 764, 30, 836, 102) == null
                && PhoneDisplay.cameraHole(1170, 2532, 3, 0, 0, 1812, 2176, 870, 30, 942, 102) == null,
                "no camera hole to line up with");
        // R118.4-6 DEV-B geometry: 1256x2760 panel, 76x140 cutout at top centre. D93 402 pt
        // (1206x2622) has 4.7 pt centred letterbox, so the hole is visible and aligned; 360 pt
        // too; D27 must remain accepted only when the frame aligns.
        String d93_402 = PhoneDisplay.cameraHole(1206, 2652, 3, 0, 0, 1256, 2760, 590, 0, 666, 140);
        String d93_360 = PhoneDisplay.cameraHole(1080, 2370, 3, 0, 0, 1256, 2760, 590, 0, 666, 140);
        String d93_390 = PhoneDisplay.cameraHole(1170, 2568, 3, 0, 0, 1256, 2760, 590, 0, 666, 140);
        check(d93_402 != null && d93_360 != null && d93_390 != null,
                "DEV-B D93 camera hole at 402/390/360 pt " + d93_402 + " " + d93_360 + " " + d93_390);
        check(PhoneDisplay.cutoutAtFrame(1206,2652,3,1256,2736,0,0,0,0,590,0,666,140,false).spec == null
                && PhoneDisplay.cutoutAtFrame(1206,2652,3,1256,2736,0,14,1256,2736,590,0,666,140,true)
                   .kind.equals("deep window"),
                "runtime frame validates and preserves real-Region rectangle classification");
        System.out.println("cameraHole DEV-B: " + d93_402 + " | " + d93_390 + " | " + d93_360);
    }
}
