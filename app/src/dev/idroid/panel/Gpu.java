// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;

import dev.idroid.panel.GpuInitPolicy.Attempt;
import dev.idroid.panel.GpuInitPolicy.Driver;
import dev.idroid.panel.GpuInitPolicy.DriverMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hardware rendering (gpu/README.md): the GPU's host, a process of this app beside iOS's.
 * The package carries it as three native libraries, the one place an app may execute a
 * file from: libgpuhost.so (gpu-host), libreims_vgpu.so (the library it holds the device
 * of) and libreims_vgpu_compile.so (the library's shader compile helper). iOS's side, the
 * Metal bundle, is among the package's assets and goes into the root at every boot, so
 * the two ends are always of one build.
 */
final class Gpu {
    private static final String TAG = "iDroid";
    /** The host's socket, in the abstract namespace, keyed to this package so old/new apps coexist. */
    private static String socket(Context c) {
        return "@" + c.getPackageName() + ".gpu";
    }
    /** The Metal bundle: the iPhone's. */
    private static final String BUNDLE = "assets/gpu/reims-graphics.bundle/";
    /** The GPU's host, as the package carries it. */
    static final String HOST = "libgpuhost.so";
    static final String[] PROGRAMS = {HOST, "libreims_vgpu_compile.so", "libidroidrelay.so"};

    private Gpu() { }

    // The host and its Vulkan library need pthread_cond_clockwait and memfd_create.
    static boolean supportsHost() {
        return Build.VERSION.SDK_INT >= 30;
    }

    /**
     * Mesa's Turnip (Adreno) and PanVK (ARM Mali Bifrost/Valhall over mali_kbase) and what loads
     * them (libidroid_vulkan.so + libadrenotools via gpu-host --driver), where the device's own
     * driver is below metal2vulkan's floor.
     */
    static final String TURNIP = "libvulkan_freedreno.so";
    static final String PANVK = "libvulkan_panfrost.so";
    private static final String SHIM = "libidroid_vulkan.so";
    /** Beside the root: the driver the last host that took a device had ("system", "turnip", "panvk"). */
    private static final String DRIVER = "gpu-driver";
    /** Monotonic init session id: every start()/probe() uses its own socket names. */
    private static final AtomicInteger SESSION = new AtomicInteger();

    /** R118.2: user preference; "auto" (default), "system", "turnip" or "panvk". */
    static final String DRIVER_MODE = "gpu_driver_mode";

    /** Last successful host launch recorded in files/gpu-driver, and whether it matches this build. */
    static final class LoadedDriver {
        final String driver;
        final String mode;
        final boolean current;
        LoadedDriver(String driver, String mode, boolean current) {
            this.driver = driver;
            this.mode = mode;
            this.current = current;
        }
    }

    static DriverMode rawDriverMode(Context c) {
        String saved = c.getSharedPreferences("panel", Context.MODE_PRIVATE)
                .getString(DRIVER_MODE, DriverMode.AUTO.name());
        try { return DriverMode.valueOf(saved); }
        catch (IllegalArgumentException e) { return DriverMode.AUTO; }
    }

    /** Preference after dropping options unsupported by this package or this device's GPU. */
    static DriverMode driverMode(Context c) {
        return GpuInitPolicy.effectiveDriverMode(rawDriverMode(c),
                turnipSupported(c), panvkSupported(c));
    }

    static void saveDriverMode(Context c, DriverMode mode) {
        DriverMode effective = GpuInitPolicy.effectiveDriverMode(mode,
                turnipSupported(c), panvkSupported(c));
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                .putString(DRIVER_MODE, effective.name()).apply();
    }

    static LoadedDriver lastLoaded(Context c) {
        File home = Kernel.home(c);
        if (home == null) return null;
        List<String> record = Kernel.lines(new File(home, DRIVER));
        if (record.isEmpty()) return null;
        String driver = record.get(0);
        String stamp = record.size() >= 2 ? record.get(1) : "";
        String mode = record.size() >= 3 ? record.get(2) : "";
        return new LoadedDriver(driver, mode, stamp(c).equals(stamp));
    }

    enum TurnipMode {
        SAFE(R.string.settings_turnip_safe, "TU_DEBUG=noubwc"),
        UBWC_HINT(R.string.settings_turnip_ubwc_hint, "TU_DEBUG=", "FD_DEV_FEATURES=enable_tp_ubwc_flag_hint=1"),
        UBWC(R.string.settings_turnip_ubwc, "TU_DEBUG="),
        SYSMEM(R.string.settings_turnip_sysmem, "TU_DEBUG=sysmem,noubwc");

        private static final String PREF = "turnip_mode";
        final int label;
        private final String[] env;

        TurnipMode(int label, String... env) {
            this.label = label;
            this.env = env;
        }

        static TurnipMode current(Context c) {
            String saved = c.getSharedPreferences("panel", Context.MODE_PRIVATE).getString(PREF, SAFE.name());
            try { return valueOf(saved); }
            catch (IllegalArgumentException e) { return SAFE; }
        }

        void save(Context c) {
            c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putString(PREF, name()).apply();
        }
    }

    /**
     * Starts the host and returns ikernel's options for a boot that draws with it; none
     * where there is no host to start (a package built without it, a file `no-gpu` beside
     * the root, a GPU the library does not take): iOS then draws on the CPU. The driver the
     * last boot's host had is tried first, then the other, where the package carries Turnip.
     * Where no driver's device is over metal2vulkan's floor, the host is tried once more
     * under the small floor (floor.rs, `small`: ARM's Mali-G78 is over that one), and then
     * draws for the wallpaper providers and, with the Camera2 provider installed, the
     * capture service, the rest of the system compositing on the CPU. The display stays on
     * the CPU.
     */
    /**
     * Experimental TEST_PATTERN (R118-D2-FIX-08.16): the same GPU host, display link and relay as
     * a boot, with --test-pattern: the host draws a deterministic pattern into the panel's layer
     * itself. No guest, ikernel, SILManager or Exclave takes part. Called only when the marker
     * file `test-pattern` is beside the guest root (MainActivity); never on a normal boot.
     */
    static List<String> startTestPattern(Context c, File home, PhoneDisplay display) {
        testPattern = true;
        try {
            return start(c, home, display, false);
        } finally {
            testPattern = false;
        }
    }

    /** True only while startTestPattern's host is being launched: adds --test-pattern. */
    private static volatile boolean testPattern;

    static List<String> start(Context c, File home, PhoneDisplay display, boolean enableCamera) {
        if (!supportsHost()) return Collections.emptyList();
        String libs = c.getApplicationInfo().nativeLibraryDir;
        File host = new File(libs, HOST);
        if (!host.exists() || new File(home, "no-gpu").exists()) return Collections.emptyList();
        File dir = new File(home, "gpu"), log = new File(home, "gpu-host.log");
        new File(dir, "tmp").mkdirs();
        try {
            File bundleDst = new File(home, "root/System/Library/Extensions/reims-graphics.bundle");
            if (!installBundle(c, BUNDLE, bundleDst)) return Collections.emptyList();
            List<Attempt> plan = attemptPlan(c, home);
            // Opt-in GPU diagnostics: a file `gpu-diag` beside the root (the app's own files, no
            // system file) makes every gpu-host and probe this app launches inherit
            // M2V_GPU_DIAG=1. Absent by default, so normal runs emit no per-frame diagnostics.
            boolean diag = new File(home, "gpu-diag").exists();
            if (diag) Log.i(TAG, "GPU diagnostics on (gpu-diag): M2V_GPU_DIAG=1 for gpu-host");
            log.delete();
            final int session = SESSION.incrementAndGet();
            final String baseSocket = socket(c);
            final boolean[] stuck = {false};
            final String[] sockets = new String[1];
            GpuInitPolicy.InitResult result = GpuInitPolicy.initialise(session, plan, (a, st, i) -> {
                if (stuck[0]) return false;
                String attemptSocket = baseSocket + "-" + session + "-" + i;
                sockets[0] = attemptSocket;
                List<String> cmd = new ArrayList<>();
                cmd.add(host.getPath());
                cmd.addAll(driver(c, a.driver));
                if (a.adapt) cmd.add("--adapt");
                List<String> flags = Kernel.lines(new File(home, "gpu-host.args"));
                if (flags.isEmpty()) cmd.add("-v"); else cmd.addAll(flags);
                if (display != null) {
                    Collections.addAll(cmd, "--mode", display.mode());
                } else {
                    int[] panel = panel(home);
                    if (panel != null) Collections.addAll(cmd, "--mode", panel[0] + "x" + panel[1]);
                }
                boolean restricted = restricted(c, a);
                if (testPattern) cmd.add("--test-pattern");
                if (!restricted || testPattern) Collections.addAll(cmd, "--display", libs + "/libidroidrelay.so");
                cmd.add(attemptSocket);
                long from = log.length();
                try {
                    Process p = launch(cmd, dir, log, a.small, diag,
                            DisplaySocketName.forApp(c.getPackageName(), android.os.Process.myUid()));
                    if (listens(p, log, from, attemptSocket)) {
                        Log.i(TAG, "the GPU's host is up (" + attemptName(a)
                                + (restricted ? ", for selected services" : "") + ")");
                        return true;
                    }
                    boolean ended = end(p);
                    Log.w(TAG, "the GPU's host did not start with " + attemptName(a));
                    if (!ended) stuck[0] = true;
                } catch (IOException | InterruptedException e) {
                    Log.w(TAG, "gpu-host launch failed for " + attemptName(a), e);
                    if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                }
                return false;
            });
            if (result.ok && result.chosen != null) {
                Attempt a = result.chosen;
                String attemptSocket = sockets[0] != null ? sockets[0] : baseSocket;
                boolean restricted = restricted(c, a);
                remember(c, home, a);
                if (restricted && !testPattern) {
                    try {
                        PosterCache.refresh(new File(home, "root"));
                    } catch (IOException e) {
                        Log.w(TAG, "cannot refresh wallpaper thumbnails", e);
                    }
                    return serviceOptions(c, home, attemptSocket, true, enableCamera);
                }
                return options(c, home, attemptSocket, a.small, enableCamera);
            }
            if (stuck[0]) Log.w(TAG, "a GPU host left its socket behind; no further attempt");
            Log.w(TAG, "no GPU's host (files/gpu-host.log): drawing on the CPU");
        } catch (IOException e) {
            Log.w(TAG, "no GPU's host: drawing on the CPU", e);
        }
        return Collections.emptyList();
    }

    private static boolean hasCameraProvider(File home) {
        return new File(home, "root/System/Library/MediaCapture/H13ISP.mediacapture").isFile()
                || new File(home, "root/System/Library/MediaCapture/H16ISP.mediacapture").isFile();
    }

    static List<String> serviceOptions(Context c, File home, boolean restricted, boolean enableCamera) {
        return serviceOptions(c, home, socket(c), restricted, enableCamera);
    }

    private static List<String> serviceOptions(Context c, File home, String socket, boolean restricted,
                                               boolean enableCamera) {
        List<String> options = new ArrayList<>();
        Collections.addAll(options, "--gpu", socket);
        // An earlier boot may have installed the ISP. Leave its files intact.
        // IOKit omits the camera if cameracaptured cannot use the GPU.
        boolean capture = enableCamera && hasCameraProvider(home);
        if (restricted) {
            Collections.addAll(options, "--gpu-only", "MercuryPosterExtension", "--gpu-only", "CollectionsPoster");
            if (capture) Collections.addAll(options, "--gpu-only", "cameracaptured");
        } else if (!capture) {
            Collections.addAll(options, "--gpu-not", "cameracaptured");
        }
        return options;
    }

    /**
     * EXPERIMENTAL: works through an experimental driver (e.g. PanVK on Mali).
     * SERVICES: GPU acceleration for wallpaper and camera services on small-floor phones, the rest drawn on the CPU.
     */
    enum Probe {
        YES, EXPERIMENTAL, SERVICES, NO_HOST, REFUSED;

        // Accelerating these services does not change scrolling or app rendering.
        boolean cpuRendering() {
            return this == SERVICES || this == NO_HOST || this == REFUSED;
        }
    }

    /**
     * Can this device's GPU draw for iOS? The host is started as a boot starts it (without
     * the display, on a socket of its own) and asked nothing: it listens once the library
     * has taken the device. With the device's driver, then bundled Mesa drivers where the
     * package carries them. A few seconds; not on the main thread.
     */
    static Probe probe(Context c) {
        if (!supportsHost()) return Probe.NO_HOST;
        File host = new File(c.getApplicationInfo().nativeLibraryDir, HOST);
        if (!host.exists()) return Probe.NO_HOST;
        File home = Kernel.home(c);
        File dir = new File(home, "gpu"), log = new File(home, "gpu-probe.log");
        new File(dir, "tmp").mkdirs();
        log.delete();
        try {
            boolean diag = new File(home, "gpu-diag").exists();
            final int session = SESSION.incrementAndGet();
            final String baseSocket = socket(c);
            final boolean[] stuck = {false};
            GpuInitPolicy.InitResult result = GpuInitPolicy.initialise(session, attemptPlan(c, home), (a, st, i) -> {
                if (stuck[0]) return false;
                String probeSocket = baseSocket + "-probe-" + session + "-" + i;
                List<String> cmd = new ArrayList<>();
                cmd.add(host.getPath());
                cmd.addAll(driver(c, a.driver));
                if (a.adapt) cmd.add("--adapt");
                Collections.addAll(cmd, "-v", probeSocket);
                long from = log.length();
                try {
                    Process p = launch(cmd, dir, log, a.small, diag, null);
                    boolean up = listens(p, log, from, probeSocket);
                    boolean ended = end(p);
                    if (!ended) stuck[0] = true;
                    if (up) return true;
                } catch (IOException | InterruptedException e) {
                    Log.w(TAG, "GPU probe launch failed for " + attemptName(a), e);
                    if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                }
                return false;
            });
            if (result.ok && result.chosen != null) {
                Attempt a = result.chosen;
                remember(c, home, a);
                if (a.driver == Driver.PANVK && a.small && !a.adapt) return Probe.EXPERIMENTAL;
                if (a.adapt) return Probe.YES;
                if (a.small && a.driver != Driver.PANVK) return Probe.SERVICES;
                return a.driver == Driver.PANVK ? Probe.EXPERIMENTAL : Probe.YES;
            }
            Log.w(TAG, "the GPU's host did not start (files/gpu-probe.log)");
        } catch (RuntimeException e) {
            Log.w(TAG, "the GPU's host probe failed", e);
        }
        return Probe.REFUSED;
    }

    /** True where an attempt only accelerates selected services, as the local 1175 policy did. */
    private static boolean restricted(Context c, Attempt a) {
        return a.small && !a.adapt && a.driver != Driver.PANVK;
    }

    private static String attemptName(Attempt a) {
        return a.driver.label + (a.adapt ? " through the 1.3 adapter" : a.small ? " small floor" : "");
    }

    private static GpuInitPolicy.Device deviceKind(Context c) {
        if (c.getPackageManager().hasSystemFeature("android.hardware.type.watch"))
            return GpuInitPolicy.Device.WATCH;
        if (c.getResources().getConfiguration().smallestScreenWidthDp >= 600)
            return GpuInitPolicy.Device.PAD;
        return GpuInitPolicy.Device.PHONE;
    }

    private static boolean hasKbase() {
        return new File("/dev/mali0").exists() || new File("/dev/mali").exists();
    }

    /** Qualcomm Adreno exposes the KGSL device; Turnip is only valid on that GPU family. */
    private static boolean hasAdreno() {
        return new File("/dev/kgsl-3d0").exists() || new File("/sys/class/kgsl").exists();
    }

    static boolean turnipSupported(Context c) {
        return GpuInitPolicy.turnipCompatible(carriesTurnip(c), hasAdreno());
    }

    static boolean panvkSupported(Context c) {
        return GpuInitPolicy.panvkCompatible(carriesPanvk(c), hasKbase());
    }

    static boolean isAdreno() {
        return hasAdreno();
    }

    /** "adreno", "mali" or "other", for the settings page's compatibility note. */
    static String gpuFamily() {
        if (hasAdreno()) return "adreno";
        if (hasKbase()) return "mali";
        return "other";
    }

    private static boolean shimPresent(Context c) {
        return new File(new File(c.getApplicationInfo().nativeLibraryDir), SHIM).exists();
    }

    private static List<Attempt> attemptPlan(Context c, File home) {
        List<Driver> order = drivers(c, home);
        List<Attempt> plan = GpuInitPolicy.attempts(deviceKind(c), order, shimPresent(c), false, true);
        if (home != null) {
            List<String> record = Kernel.lines(new File(home, DRIVER));
            GpuInitPolicy.promoteRemembered(plan, record, stamp(c));
            if (new File(home, "gpu-adapt").exists()) {
                // Experimental opt-in: try the 1.3 adapter first (fall through to the rest on failure).
                for (int i = 0; i < plan.size(); i++) {
                    if (plan.get(i).adapt) {
                        Attempt adapt = plan.remove(i);
                        plan.add(0, adapt);
                        break;
                    }
                }
            }
        }
        return plan;
    }

    private static boolean hasDriver(Context c, Driver drv) {
        if (drv == Driver.SYSTEM) return true;
        File libs = new File(c.getApplicationInfo().nativeLibraryDir);
        if (!new File(libs, SHIM).exists()) return false;
        String lib = drv == Driver.PANVK ? PANVK : TURNIP;
        return new File(libs, lib).exists();
    }

    /**
     * R118.2: the drivers to try, in order. The preference is constrained by the device GPU
     * family, so Turnip is never forced on Mali/MediaTek/other GPUs; explicit System is
     * strictly system-only; explicit Turnip lists System after it as a safe fallback.
     */
    private static List<Driver> drivers(Context c, File home) {
        DriverMode mode = driverMode(c);
        List<Driver> available = GpuInitPolicy.availableDrivers(shimPresent(c),
                carriesTurnip(c), carriesPanvk(c), hasAdreno(), hasKbase(), mode);
        if (home == null) return GpuInitPolicy.orderDrivers(available, mode, false,
                Collections.emptyList(), stamp(c));
        String currentStamp = stamp(c);
        List<String> saved = Kernel.lines(new File(home, DRIVER));
        return GpuInitPolicy.orderDrivers(available, mode,
                preferTurnip(home, currentStamp), saved, currentStamp);
    }

    static boolean preferTurnip(File home, String stamp) {
        List<String> record = Kernel.lines(new File(home, DRIVER));
        return record.size() >= 2 && record.get(0).equals("turnip") && record.get(1).equals(stamp);
    }

    static boolean carriesTurnip(Context c) {
        return hasDriver(c, Driver.TURNIP);
    }

    static boolean carriesPanvk(Context c) {
        return hasDriver(c, Driver.PANVK);
    }

    private static List<String> driver(Context c, Driver drv) {
        List<String> o = new ArrayList<>();
        if (drv == Driver.SYSTEM) return o;
        String libs = c.getApplicationInfo().nativeLibraryDir;
        if (drv == Driver.PANVK) {
            Collections.addAll(o,
                    "--env", "IDROID_VULKAN_DRIVER_NAME=" + PANVK,
                    "--env", "PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1",
                    "--env", "MESA_VK_ENABLE_SUBMIT_THREAD=1",
                    "--driver", libs);
        } else {
            Collections.addAll(o, "--env", "IDROID_VULKAN_DRIVER_NAME=" + TURNIP);
            for (String env : TurnipMode.current(c).env) Collections.addAll(o, "--env", env);
            Collections.addAll(o, "--driver", libs);
        }
        return o;
    }

    /** Records the attempt that took the device, with this package's and this system's stamp. */
    private static void remember(Context c, File home, Attempt a) {
        if (home == null) return;
        String mode = a.adapt ? "adapt" : a.small ? "small" : "";
        String record = a.driver.id + "\n" + stamp(c) + "\n" + mode + "\n";
        try (OutputStream out = new FileOutputStream(new File(home, DRIVER))) {
            out.write(record.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "cannot record the GPU's driver", e);
        }
    }

    /** This package's install (its last update) and this system's build, the drivers' both. */
    private static String stamp(Context c) {
        long installed = 0;
        try {
            installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            Log.w(TAG, "no package info", e);
        }
        return installed + " " + android.os.Build.FINGERPRINT;
    }

    /**
     * Ends a host that did not take the device, and waits for it, so that its socket is free for
     * the next: SIGTERM first, which ends a host that has not started at once (gpu-host.cpp,
     * exit_on_sigterm), then SIGKILL after 3 s, waited for 3 s more. False where it has not ended
     * then (inside a call to the GPU's driver, which a SIGKILL waits for): its socket may still be
     * taken, and the caller tries no other host, so that iOS boots on the CPU without waiting.
     */
    private static boolean end(Process p) throws InterruptedException {
        p.destroy();
        if (p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) return true;
        p.destroyForcibly();
        return p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** The host started in `dir`, its output added to `log`, its caches (compiled pipelines) under HOME. */
    private static Process launch(List<String> cmd, File dir, File log, boolean small, boolean diag,
                                  String displaySocket) throws IOException {
        File mesaCache = new File(dir, ".cache/mesa");
        mesaCache.mkdirs();
        ProcessBuilder b = new ProcessBuilder(cmd)
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        b.environment().remove(DisplaySocketName.ENV);
        if (displaySocket != null) b.environment().put(DisplaySocketName.ENV, displaySocket);
        b.environment().put("HOME", dir.getPath());
        b.environment().put("XDG_CACHE_HOME", new File(dir, ".cache").getPath());
        b.environment().put("MESA_SHADER_CACHE_DIR", mesaCache.getPath());
        b.environment().put("MESA_SHADER_CACHE_MAX_SIZE", "512M");
        if (small) b.environment().put("M2V_SMALL_FLOOR", "1");
        if (diag) b.environment().put("M2V_GPU_DIAG", "1");
        b.environment().put("TMPDIR", new File(dir, "tmp").getPath());
        return b.start();
    }

    /**
     * Whether the host listens on `socket` within 15 s, once it has its device, and is still
     * running then. A host that ends, even after saying it listens, or a driver the library
     * refuses (which it says, and then ends), is no. `from`: the log's length before the host
     * started, so that only its own output counts, however fast it comes.
     */
    private static boolean listens(Process p, File log, long from, String socket)
            throws InterruptedException {
        String ready = "gpu-host: listening on " + socket + "\n";
        for (int i = 0; i < 150; i++) {
            // Its line first, then whether it runs: a host that ends after the line is no.
            boolean said = says(log, from, ready);
            if (!p.isAlive()) return false;
            if (said) return true;
            Thread.sleep(100);
        }
        return false;
    }

    /**
     * The panel the guest draws, from the identity the firmware's preparation wrote
     * (kernel/identity.cpp), or null where there is none or it is the default's.
     */
    private static int[] panel(File home) {
        int w = 0, h = 0;
        for (String line : Kernel.lines(new File(home, "root/System/Library/Caches/idroid/identity"))) {
            try {
                if (line.startsWith("panel_width=")) w = Integer.parseInt(line.substring(12).trim());
                else if (line.startsWith("panel_height=")) h = Integer.parseInt(line.substring(13).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return w > 0 && h > 0 ? new int[]{w, h} : null;
    }

    /** The probe's own log, kept short enough to read and paste from the setup screen. */
    static String probeDetail(Context c, Probe outcome) {
        StringBuilder detail = new StringBuilder();
        // NO_HOST did not run the host or replace a log left by an earlier probe.
        if (outcome != Probe.NO_HOST) {
            File log = new File(Kernel.home(c), "gpu-probe.log");
            try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
                byte[] b = new byte[(int) Math.min(r.length(), 65536)];
                r.readFully(b);
                for (String line : new String(b, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                    line = line.trim();
                    if (!line.contains("the device is below the runtime floor: it lacks")
                            && !line.contains("the device is below the runtime's floor: it lacks")
                            && !line.startsWith("gpu-host:")
                            && !line.startsWith("libidroid_vulkan:")) continue;
                    int limit = Math.min(1024, 4096 - detail.length() - (detail.length() > 0 ? 1 : 0));
                    if (limit < 2) break;
                    if (detail.length() > 0) detail.append('\n');
                    detail.append(line.length() > limit ? line.substring(0, limit - 1) + "…" : line);
                    if (detail.length() >= 4096) break;
                }
            } catch (IOException e) {
                // A missing or unreadable log is a finding too, not another probe.
            }
        }
        return outcome.name() + "\n" + (detail.length() == 0
                ? c.getString(R.string.gpu_detail_missing) : detail.toString());
    }

    /** What scripts/boot-gpu.sh gives ikernel, and why, is said there. */
    private static List<String> options(Context c, File home, String socket, boolean small,
                                        boolean enableCamera) {
        List<String> o = serviceOptions(c, home, socket, false, enableCamera);
        Collections.addAll(o, "--system-env", "CA_DISABLE_PRECOMPILED_PIPELINES=1",
                "--system-env", "CA_DISABLE_COMPRESSED_CG_IMAGES=1");
        Collections.addAll(o, "--system-env", "RB_DISABLE_GPU=1",
                "--system-env", "CA_DISABLE_COMPUTE_BLUR=1",
                "--system-env", "CA_DISABLE_BACKDROP_COMPUTE=1");
        // iOS draws as often as this screen refreshes, up to the rate the system allows.
        // The fastest advertised mode can be above that (a 165 Hz mode on a panel capped
        // at 120 Hz): asking for it makes SurfaceFlinger repeat and drop frames unevenly.
        // Sampled at boot, this fixes the guest's beat for the session: kernel/main.cpp
        // takes it from --refresh into the guest's environment once, and nothing can
        // change it short of a reboot. The boot rate ignores battery saver: capping it
        // at 60 Hz under saver would latch the guest there for the whole session.
        // PanelView caps only its own window and layer requests at 60 Hz while saver
        // is on, and lets them back to the guest's rate when saver goes off. While
        // saver is on the guest may pace above the 60 Hz panel until saver turns off.
        // Settings' refresh rate lowers that rate, for this boot, the same way: the guest then
        // paces its frames at the limit and PanelView asks the panel for its reported rate.
        // Keep 60 Hz on small-floor GPUs (e.g. 2-core Mali-G57) so high-refresh panels do not saturate them.
        float allowed = allowedRate(c, small);
        int limit = RefreshMode.current(c).hz;
        if (limit > 0 && allowed > limit) allowed = limit;
        if (allowed >= 10) Collections.addAll(o, "--refresh", String.valueOf(Math.round(allowed)));
        return o;
    }

    /**
     * The refresh rate Settings gives iOS from the next boot: as fast as the screen allows, or
     * lowered to 60 or 30 Hz (steadier motion and less battery; the least work for a slow
     * processor). The one source of the guest's --refresh, with allowedRate.
     */
    enum RefreshMode {
        AUTO(R.string.settings_refresh_auto, R.string.settings_refresh_auto_detail, 0),
        HZ60(R.string.settings_refresh_60, R.string.settings_refresh_60_detail, 60),
        HZ30(R.string.settings_refresh_30, R.string.settings_refresh_30_detail, 30);

        private static final String PREF = "refresh_mode";
        /** The earlier "Limit to 60 Hz" switch: still read, so that a person who set it keeps it. */
        private static final String LEGACY_CAP_60 = "cap-60hz";
        final int label;
        final int detail;
        /** The limit in Hz; 0 for none. */
        final int hz;

        RefreshMode(int label, int detail, int hz) {
            this.label = label;
            this.detail = detail;
            this.hz = hz;
        }

        static RefreshMode current(Context c) {
            android.content.SharedPreferences prefs = c.getSharedPreferences("panel", Context.MODE_PRIVATE);
            String saved = prefs.getString(PREF, null);
            if (saved == null) return prefs.getBoolean(LEGACY_CAP_60, false) ? HZ60 : AUTO;
            try { return valueOf(saved); }
            catch (IllegalArgumentException e) { return AUTO; }
        }

        void save(Context c) {
            c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putString(PREF, name()).apply();
        }
    }

    /**
     * ikernel's --refresh for a boot that draws on the CPU, where options() is not used: the
     * limit where it is under what the screen allows, otherwise 0, nothing to pass.
     */
    static int limitedRate(Context c) {
        int limit = RefreshMode.current(c).hz;
        return limit > 0 && allowedRate(c, false) > limit ? limit : 0;
    }

    /**
     * The rate the default display may refresh at: its highest mode at its current
     * resolution at or under the peak the system allows (`saver`: capped at 60 Hz).
     * 0 with no display.
     */
    static float allowedRate(Context c, boolean saver) {
        DisplayManager dm = c.getSystemService(DisplayManager.class);
        Display d = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (d == null) return 0;
        Display.Mode now = d.getMode();
        if (now == null) return 0;
        float active = now.getRefreshRate();
        float peak = Settings.System.getFloat(c.getContentResolver(), "peak_refresh_rate", 0);
        if (saver) peak = Math.min(peak == 0 ? 60 : peak, 60);
        float allowed = 0;
        // No known cap (no setting): keep the fastest mode at this resolution, as
        // before. With a cap but no mode fitting under it, clamp to the cap.
        for (Display.Mode m : d.getSupportedModes())
            if (m.getPhysicalWidth() == now.getPhysicalWidth()
                    && m.getPhysicalHeight() == now.getPhysicalHeight()
                    && (peak == 0 || m.getRefreshRate() <= peak + 1))
                allowed = Math.max(allowed, m.getRefreshRate());
        if (allowed == 0) allowed = peak == 0 ? active : Math.min(active, peak);
        return allowed;
    }

    /** The bundle's files (those under `from` in the package) into `to`, where they differ; false where the package has none. */
    private static boolean installBundle(Context c, String from, File to) throws IOException {
        return BundleAssets.install(
                new File(c.getApplicationInfo().sourceDir), from, to, false, GuestFiles::chmod) > 0;
    }

    /** Whether `log`, from byte `from` on (its first 64 KiB of that), says `what`. */
    private static boolean says(File log, long from, String what) {
        try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
            r.seek(Math.min(from, r.length()));
            byte[] b = new byte[(int) Math.min(r.length() - r.getFilePointer(), 65536)];
            r.readFully(b);
            return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).contains(what);
        } catch (IOException e) {
            return false;
        }
    }
}
