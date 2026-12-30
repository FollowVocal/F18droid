// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Supported iOS 18.6.2 (22G100) targets: iPhone 14 (iPhone14,7 / D27, the default) and
 * iPhone 16 Pro (iPhone17,1 / D93). Both use Darwin 24.6.0 but keep separate firmware,
 * identity and cache namespaces.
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
            50_000_000_000L, 1170f / 2532f, 1170, "24.6.0"),
    IPHONE16PRO("iPhone17,1-ios18", "iPhone 16 Pro", "iPhone", "iOS", "18.6.2", "22G100", "ios18-iphone16pro",
            "https://updates.cdn-apple.com/2025SummerFCS/fullrestores/093-21361/F0033AA8-4016-4030-BA3A-5C6E3E1FE7D4/"
                    + "iPhone17,1_18.6.2_22G100_Restore.ipsw",
            9850511772L,
            new String[] {"Firmware/all_flash/DeviceTree.d93ap.im4p", "043-19349-102.dmg.aea", "043-19259-102.dmg.aea", "043-18719-102.dmg.aea"},
            // The D93 tree's packed size (64653), then cryptex, system, ExclaveOS (Ap,ExclaveOS AEA in BuildManifest).
            new long[] {64653L, 1677721600L, 7180648448L, 239075328L},
            new long[] {14_000_000_000L, 4_500_000_000L, 10_000_000L, 10_000_000L, 300_000_000L},
            55_000_000_000L, 1206f / 2622f, 1206, "24.6.0");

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

    /** The selected hardware profile's display limits (D27 upstream / D93 402pt native). */
    PhoneDisplay.Profile displayProfile() {
        return this == IPHONE16PRO ? PhoneDisplay.D93 : PhoneDisplay.D27;
    }

    /** Default logical width in points for the selected profile. */
    static int displayDefaultPoints(Context c) {
        return current(c).displayProfile().defaultPoints;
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
        return new PhoneDisplay(current(c).displayProfile(), points, quality,
                power != null && power.isPowerSaveMode(), sides[0], sides[1]);
    }

    /**
     * The Android camera cutout of the current panel as the Guest sees it, for SpringBoard's
     * status bar / Dynamic Island (upstream 6e6ef80). Only D93 has a Dynamic Island identity;
     * D27 keeps its notch layout and is never given IDROID_CAMERA_HOLE.
     */
    /** One camera cutout: display-pixel bounds and whether its Region is an actual rectangle. */
    private static final class Hole {
        final float left, top, right, bottom;
        final boolean rectangle;

        Hole(android.graphics.Rect r, boolean rectangle) {
            this.left = r.left; this.top = r.top; this.right = r.right; this.bottom = r.bottom;
            this.rectangle = rectangle;
        }
    }

    private static Hole readHole(android.view.Display d, android.graphics.Point real) {
        android.view.DisplayCutout cutout = d == null ? null : d.getCutout();
        if (cutout == null) return null;
        java.util.List<android.graphics.Rect> bounds = cutout.getBoundingRects();
        if (bounds == null || bounds.size() != 1) return null;
        d.getRealSize(real);
        if (real.x <= 0 || real.y <= 0) return null;
        android.graphics.Rect hole = bounds.get(0);
        android.graphics.Path outline = android.os.Build.VERSION.SDK_INT >= 31 ? cutout.getCutoutPath() : null;
        boolean rectangle = false;
        if (outline != null) {
            // A non-null path is the authoritative outline. If it has no fillable area
            // (e.g. only isolated anchors), reject instead of substituting the bounding box.
            android.graphics.Region region = cutoutRegion(outline, real.x, real.y);
            if (region == null || region.isEmpty()) return null;
            hole = region.getBounds();
            rectangle = region.isRect();
        }
        if (hole.isEmpty() || hole.left < 0 || hole.top < 0 || hole.right > real.x || hole.bottom > real.y)
            return null;
        return new Hole(hole, rectangle);
    }

    @SuppressWarnings("deprecation")
    static String cameraHole(Context c, PhoneDisplay display) {
        if (c == null || display == null || display.profile != PhoneDisplay.D93) return null;
        try {
            if (android.os.Build.VERSION.SDK_INT < 29) return null;
            android.hardware.display.DisplayManager dm =
                    c.getSystemService(android.hardware.display.DisplayManager.class);
            android.view.Display d = dm == null ? null : dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (d == null) return null;
            android.graphics.Point real = new android.graphics.Point();
            Hole h = readHole(d, real);
            if (h == null) return null;
            boolean pixels = c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE)
                    .getBoolean(PhoneDisplay.PIXEL_PERFECT, false);
            int[] nav = new int[3];
            int rotation = d.getRotation();
            if (android.os.Build.VERSION.SDK_INT >= 30
                    && c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(MainActivity.NAV_BAR, false)) {
                int[] raw = navigationBarInsets(c);
                int[] live = raw == null ? null : java.util.Arrays.copyOfRange(raw, 0, 3);
                int[] stable = raw == null ? null : java.util.Arrays.copyOfRange(raw, 3, 6);
                int[] gestures = raw == null ? null : java.util.Arrays.copyOfRange(raw, 6, 9);
                nav = NavigationInsets.resolve(true, live, stable, cachedNavigationInsets(),
                        gestures, real.x, real.y);
                // MainActivity is portrait-locked. A rotating system bar snapshot does not
                // describe its portrait pane, so leave the Guest's native geometry in place.
                if (rotation != 0 && (nav[0] != 0 || nav[1] != 0 || nav[2] != 0)) return null;
            }
            return PhoneDisplay.cutout(display.width, display.height, display.scale, nav[0], nav[1],
                    nav[2], rotation, real.x, real.y, h.left, h.top, h.right, h.bottom,
                    h.rectangle, DisplaySetting.load(c), pixels).spec;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The cutout for the frame PanelView actually drew: frameLeft..Bottom and the pane size are
     * display pixels; panelWidth/Height and scale are the Guest panel's own. Null when D93 has
     * no usable cutout or the frame cannot align one.
     */
    @SuppressWarnings("deprecation")
    static String cameraHoleForFrame(Context c, int panelWidth, int panelHeight, int scale,
            int paneWidth, int paneHeight,
            float frameLeft, float frameTop, float frameRight, float frameBottom) {
        if (c == null || Device.current(c) != Device.IPHONE16PRO
                || panelWidth <= 0 || panelHeight <= 0 || scale <= 0) return null;
        try {
            if (android.os.Build.VERSION.SDK_INT < 29) return null;
            android.hardware.display.DisplayManager dm =
                    c.getSystemService(android.hardware.display.DisplayManager.class);
            android.view.Display d = dm == null ? null : dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            android.graphics.Point real = new android.graphics.Point();
            Hole h = readHole(d, real);
            if (h == null) return null;
            return PhoneDisplay.cutoutAtFrame(panelWidth, panelHeight, scale, paneWidth, paneHeight,
                    frameLeft, frameTop, frameRight, frameBottom,
                    h.left, h.top, h.right, h.bottom, h.rectangle).spec;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Raster bounds exclude isolated move-to anchors in OEM cutout paths. */
    static android.graphics.Region cutoutRegion(android.graphics.Path outline, int width, int height) {
        if (outline == null || width <= 0 || height <= 0) return null;
        android.graphics.Region region = new android.graphics.Region();
        return region.setPath(outline, new android.graphics.Region(0, 0, width, height)) ? region : null;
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

    /** The product type (iPhone14,7 / iPhone17,1) from the profile name. */
    String productType() {
        int dash = model.indexOf('-');
        return dash < 0 ? model : model.substring(0, dash);
    }

    /** The name the device picker shows: model name followed by its product type. */
    String displayName() {
        return name + " (" + productType() + ")";
    }

    /** The supported targets; the original iPhone 14 remains first and the default. */
    static Device[] listed() {
        return new Device[] {IOS18, IPHONE16PRO};
    }

    /** Resolves a saved profile model name; null when it is not a supported target. */
    static Device forModel(String model) {
        if (model == null) return null;
        for (Device d : listed()) if (d.model.equals(model)) return d;
        return null;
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
    /** Counts Device.select calls so host/device switch-safety tests prove failures never commit. */
    static final AtomicInteger SELECT_CALLS = new AtomicInteger();

    /**
     * The device the app is now. No saved selection (or no Context, as in host EXIF tests)
     * keeps the historical iPhone 14 default. A saved selection that is not a listed target
     * is rejected explicitly instead of silently falling back to iPhone 14.
     */
    static Device current(Context c) {
        Device d = current;
        if (d != null) return d;
        if (c == null) return IOS18;
        File f = new File(c.getFilesDir(), "device");
        if (!f.exists()) {
            current = IOS18;
            return IOS18;
        }
        final String saved;
        try {
            saved = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new IllegalStateException("cannot read device selection", e);
        }
        Device picked = forModel(saved);
        if (picked == null) throw new IllegalArgumentException("unknown device selection: " + saved);
        current = picked;
        return picked;
    }

    /** Keeps the chosen profile name for scripts and fwprep; only listed targets are accepted. */
    static void select(Context c, Device d) {
        SELECT_CALLS.incrementAndGet();
        if (c == null) throw new IllegalArgumentException("missing context for device selection");
        Device picked = forModel(d == null ? null : d.model);
        if (picked == null) throw new IllegalArgumentException("unknown device: " + d);
        try {
            java.nio.file.Path target = new File(c.getFilesDir(), "device").toPath();
            java.nio.file.Path temporary = Files.createTempFile(target.getParent(), ".device-", ".tmp");
            try {
                try (java.io.FileOutputStream output = new java.io.FileOutputStream(temporary.toFile())) {
                    output.write(picked.model.getBytes(StandardCharsets.UTF_8));
                    output.getFD().sync();
                }
                Files.move(temporary, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                // A failed write or rename leaves the previous file in place.
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException e) {
                    android.util.Log.w("iDroid", "cannot remove temporary device selection", e);
                }
            }
        } catch (IOException e) {
            android.util.Log.w("iDroid", "cannot keep the choice of device", e);
            // Do not cache a choice that was not persisted: the caller must report failure
            // and Device.current() must keep agreeing with files/device.
            throw new IllegalStateException("cannot keep the choice of device " + picked.model, e);
        }
        current = picked;
    }
}
