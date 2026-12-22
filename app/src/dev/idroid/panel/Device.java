// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The single supported target of this iOS 18 research branch: iPhone 14 (iPhone14,7),
 * profile iPhone14,7-ios18, iOS 18.6.2 (22G100), Darwin 24.6.0. The iOS 27 profile was
 * removed in R61; only this verified target is listed and selected.
 */
enum Device {
    IOS18("iPhone14,7-ios18", "iPhone 14", "iPhone", "iOS", "18.6.2", "22G100", "ios18",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-20981/FB2735B0-A2A2-43AB-8483-331E776BF71F/"
                    + "iPhone14,7_18.6.2_22G100_Restore.ipsw",
            9178153651L,
            new String[] {"Firmware/all_flash/DeviceTree.d27ap.im4p", "043-19195-102.dmg.aea", "043-19442-102.dmg.aea"},
            // The tree's packed size (50882), then the two stored images: cryptex, system.
            new long[] {50882L, 1677721600L, 6979321856L},
            new long[] {12_000_000_000L, 4_500_000_000L, 10_000_000L, 10_000_000L, 300_000_000L},
            50_000_000_000L, 1170f / 2532f, 1170, "24.6.0");

    /** The model, as fwprep's `-device` takes it, and what the guide calls the device and its system. */
    final String model, name, kind, system, version, build, darwin;
    private final String subdirectory;
    final String ipswUrl;
    final long ipswSize;
    /** The IPSW's members the app downloads, the device tree first, with their sizes in the archive. */
    final String[] members;
    final long[] sizes;
    /** FirmwareInstall's weights in step order (system, cryptex, cache, registry, data). */
    final long[] installWeights;
    /** Free storage the whole installation needs (Setup.storageNeededWhole). */
    final long storageNeeded;
    /** The panel's shape until the first frame says. */
    final float aspect;
    /** The panel's width in its own pixels, likewise. */
    final int panelWidth;

    Device(String model, String name, String kind, String system, String version, String build, String subdirectory, String ipswUrl,
           long ipswSize, String[] members, long[] sizes, long[] installWeights, long storageNeeded, float aspect, int panelWidth,
           String darwin) {
        this.model = model;
        this.name = name;
        this.kind = kind;
        this.system = system;
        this.version = version;
        this.build = build;
        this.subdirectory = subdirectory;
        this.ipswUrl = ipswUrl;
        this.ipswSize = ipswSize;
        this.members = members;
        this.sizes = sizes;
        this.installWeights = installWeights;
        this.storageNeeded = storageNeeded;
        this.aspect = aspect;
        this.panelWidth = panelWidth;
        this.darwin = darwin;
    }

    /**
     * The phone display for the current physical host, with the same geometry for Settings,
     * kernel launch and GPU rendering. Upstream #1860 passes the host panel's physical short
     * and long sides; when the persistent navigation bar is enabled its insets are removed
     * first (PR #1860 review follow-up) so the fitted rectangle matches the pane PanelView
     * actually receives instead of leaving side margins.
     */
    private static volatile int navInsetLeft, navInsetRight, navInsetBottom;

    /** MainActivity reports the real navigation-bar insets it pads the PanelView by. */
    static void rememberNavigationInsets(int left, int right, int bottom) {
        navInsetLeft = Math.max(0, left);
        navInsetRight = Math.max(0, right);
        navInsetBottom = Math.max(0, bottom);
    }

    /** The last navigation-bar insets reported by a real window, for background boot fallback. */
    static int[] cachedNavigationInsets() {
        return new int[]{navInsetLeft, navInsetRight, navInsetBottom};
    }

    /**
     * Raw navigation-bar candidates from the current window:
     * visible insets (0..2), insets ignoring visibility (3..5), mandatory gesture insets (6..8).
     */
    @android.annotation.TargetApi(30)
    private static int[] navigationBarInsets(Context c) {
        android.view.WindowManager wm = c.getSystemService(android.view.WindowManager.class);
        if (wm == null) return new int[9];
        android.view.WindowInsets insets = wm.getCurrentWindowMetrics().getWindowInsets();
        android.graphics.Insets nav = insets.getInsets(android.view.WindowInsets.Type.navigationBars());
        android.graphics.Insets frame = insets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.navigationBars());
        android.graphics.Insets gesture = insets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.mandatorySystemGestures());
        return new int[]{
                nav.left, nav.right, nav.bottom,
                frame.left, frame.right, frame.bottom,
                gesture.left, gesture.right, gesture.bottom
        };
    }

    static PhoneDisplay phoneDisplay(Context c, int points, int quality) {
        int w = 0, h = 0;
        try {
            android.hardware.display.DisplayManager dm =
                    c.getSystemService(android.hardware.display.DisplayManager.class);
            android.view.Display d = dm == null ? null : dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            android.view.Display.Mode mode = d == null ? null : d.getMode();
            if (mode != null) {
                w = mode.getPhysicalWidth();
                h = mode.getPhysicalHeight();
            }
        } catch (RuntimeException ignored) {
        }
        boolean keepNav = false;
        int[] raw = null;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.content.SharedPreferences panel =
                        c.getSharedPreferences("panel", Context.MODE_PRIVATE);
                keepNav = panel.getBoolean(MainActivity.NAV_BAR, false);
                if (keepNav) raw = navigationBarInsets(c);
            }
        } catch (RuntimeException ignored) {
        }
        int navLeft = 0, navRight = 0, navBottom = 0;
        if (keepNav) {
            // Background boot threads and Settings do not always have a Live window for
            // WindowManager to report insets against; fall back to the last real insets
            // reported by MainActivity's PanelView container. A ROM that hides its transparent
            // gesture bar from WindowInsets can still expose the frame through the
            // ignoring-visibility and mandatory-gesture candidates.
            int[] live = raw == null ? null : new int[]{raw[0], raw[1], raw[2]};
            int[] frame = raw == null ? null : new int[]{raw[3], raw[4], raw[5]};
            int[] gesture = raw == null ? null : new int[]{raw[6], raw[7], raw[8]};
            int[] nav = NavigationInsets.resolve(true, live, frame,
                    cachedNavigationInsets(), gesture, w, h);
            navLeft = nav[0];
            navRight = nav[1];
            navBottom = nav[2];
            if (navLeft != 0 || navRight != 0 || navBottom != 0) {
                rememberNavigationInsets(navLeft, navRight, navBottom);
            }
        }
        int[] sides = PhoneDisplay.usablePanel(w, h, navLeft, navRight, navBottom, keepNav);
        android.os.PowerManager power = c.getSystemService(android.os.PowerManager.class);
        return new PhoneDisplay(points, quality, power != null && power.isPowerSaveMode(),
                sides[0], sides[1]);
    }

    /** What is downloaded, in all. */
    long downloadTotal() {
        long n = 0;
        for (long s : sizes) n += s;
        return n;
    }

    boolean ios() {
        return true;
    }

    /** The device tree's file name (the download keeps the base name). */
    String deviceTree() {
        return members[0].substring(members[0].lastIndexOf('/') + 1);
    }

    /** Where this device's root, firmware and logs are. */
    File home(Context c) {
        File d = new File(c.getFilesDir(), subdirectory);
        d.mkdirs();
        return d;
    }

    /** The single supported target. */
    static Device[] listed() {
        return new Device[] {IOS18};
    }

    /** Whether this device's firmware is installed (Kernel.hasFirmware; makes no directory). */
    boolean installed(Context c) {
        File home = new File(c.getFilesDir(), subdirectory);
        return new File(home, "root/sbin/launchd").exists();
    }

    CharSequence words(CharSequence text) {
        return text;
    }

    private static volatile Device current;

    /** The device the app is now: always the single supported iOS 18 target. */
    static Device current(Context c) {
        Device d = current;
        if (d != null) return d;
        current = IOS18;
        return IOS18;
    }

    /** Keeps the profile name for scripts and fwprep; no other device can be selected. */
    static void select(Context c, Device d) {
        try {
            Files.write(new File(c.getFilesDir(), "device").toPath(), IOS18.model.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            android.util.Log.w("iDroid", "cannot keep the choice of device", e);
        }
        current = IOS18;
    }
}
