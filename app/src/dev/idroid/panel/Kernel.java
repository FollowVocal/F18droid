// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;

/**
 * iOS on this device: ikernel (the native library libikernel.so of this package, an
 * executable) running the firmware in the app's data directory, launchd first. Its
 * processes are children of the app's process and share its identity and sandbox. So is
 * the GPU's host (Gpu), started before them where the device has a GPU for it.
 */
final class Kernel {
    private static final String TAG = "iDroid";
    private static final long PANEL_GONE_MS = 5000;  // for a killed system's panel link to close
    /**
     * The port of the running system's panel link; the speaker's is the one after it.
     * PanelLink.PORT, unless another program had that pair when the system was booted (#114).
     */
    static volatile int panelPort = PanelLink.PORT;
    static volatile BootStats stats;
    private static Process process;  // the first ikernel process (launchd), if this app process started it
    private static volatile HostRuntimeHash.ProcessIdentity managedExperimental;
    private static volatile File managedExperimentalRecord;
    private static volatile int generation;  // one more for each boot, to tell a watcher its boot is gone
    private static final Object bootLock = new Object();  // a boot beginning and a watcher reporting do not cross
    // R117.6: Android hardware decoder bridge for Guest videocodecd (upstream aece28c43).
    private static VideoDecoderLink video;

    enum State { NO_FIRMWARE, RUNNING, FAILED }

    private Kernel() { }

    /** The directory of the device the app is now (Device): files/ for the phone. */
    static File home(Context c) {
        return Device.current(c).home(c);
    }

    /** Is the firmware's root file system in place (scripts/demo.sh puts it there)? */
    static boolean hasFirmware(Context c) {
        return new File(home(c), "root/sbin/launchd").exists();
    }

    private static volatile String lastFailure;

    /** Why the last boot attempt was refused or failed, for the FAILED screen; null otherwise. */
    static String lastFailure() { return lastFailure; }

    /**
     * Boots iOS unless it is running already (from this or an earlier app process). The
     * version refresh and its structural check go through BootGuard (the single launch-control
     * flow): a missing/failing/timed-out/interrupted fwprep or an inconsistent registry/identity
     * never reaches the ikernel launcher, and State.FAILED carries the reason for MainActivity.
     */
    static synchronized State boot(Context c) {
        if (!hasFirmware(c)) return State.NO_FIRMWARE;
        if (process != null && process.isAlive()) {
            attachVideoSupport(c, home(c));
            return State.RUNNING;
        }
        ExitReport.finish();
        NetworkLink.start(c, home(c));
        CellularLink.start(c, home(c));
        panelPort = savedPort(c);  // of a system an earlier app process booted
        final File home = home(c);
        // R117.1.4F limited validation: a TEST_KEY_BUILD with a signed deployment
        // manifest uses the isolated experimental-test-root and never touches the
        // production root (no BootGuard/prepareRoot/HomeReady on files/ios18/root).
        if (ApprovedBuildHashes.TEST_KEY_BUILD
                && new File(home, ExperimentalDeploymentManifest.FILE_NAME).isFile()) {
            return bootExperimentalTest(c, home);
        }
        final File root = new File(home, "root");
        final boolean camera = c.getSharedPreferences("panel", Context.MODE_PRIVATE)
                .getBoolean(CameraLink.ENABLED, true);
        final BootStats[] bootRef = new BootStats[1];
        lastFailure = null;
        BootGuard.Plan plan = new BootGuard.Plan();
        plan.fwprep = GuestFiles.fwprepBinary(c);
        plan.registryCommand = GuestFiles.registryCommand(c, root);
        plan.verifyCommand = GuestFiles.verifyCommand(c, root);
        plan.registryLog = GuestFiles.registryLog(home);
        plan.verifyLog = GuestFiles.verifyLog(home);
        plan.registryLogLabel = GuestFiles.displayPath(c, plan.registryLog);
        plan.verifyLogLabel = GuestFiles.displayPath(c, plan.verifyLog);
        plan.alreadyRunning = Kernel::panelAnswers;
        plan.beforePrepare = () -> {
            synchronized (bootLock) {
                killAll(home);  // what is left of a boot that no longer serves the panel
                ++generation;  // a watcher of the last boot's end belongs to that one, not this
            }
            BootStats b = new BootStats(android.os.SystemClock.elapsedRealtime(), DisplayLink.frames());
            stats = b;
            bootRef[0] = b;
            HomeReady.forget(c);  // the new system says again when its Home Screen is up
            new InstallJobs(home).discardPreviews();
        };
        plan.prepareRoot = () -> GuestFiles.prepareRoot(c, root);
        plan.cameraPrep = camera ? () -> GuestFiles.prepareCamera(c, root) : null;
        plan.logger = new BootGuard.Logger() {
            @Override public void warn(String message) { Log.w(TAG, message); }
            @Override public void info(String message) { Log.i(TAG, message); }
        };
        plan.launch = () -> {
            CameraControl.recordBoot(c, camera);
            launchKernel(c, home, bootRef[0], camera);
        };
        BootGuard.Result result = BootGuard.run(plan);
        switch (result.outcome) {
            case ALREADY_RUNNING:
                attachVideoSupport(c, home);
                return State.RUNNING;
            case STARTED:
                return State.RUNNING;
            case FAILED:
            default:
                return bootGuardFailed(c, bootRef[0], result.detail);
        }
    }

    /**
     * The ikernel start entry, called by BootGuard only after the registry refresh and both
     * structural version checks passed. Kept separate so the guard's tests can prove this is
     * never reached on a guard failure.
     */
    private static void launchKernel(Context c, File home, BootStats boot, boolean camera) throws IOException {
        // R117.1.4C real boot integration: selection runs on every boot before any
        // ikernel.args / ikernel.run is read. No experiment token => production.
        ExperimentalIntegrationController.Outcome selection =
                ExperimentalIntegrationController.evaluate(experimentalRequest(c, home));
        if (selection.decision == KernelSelectionPolicy.Decision.BLOCKED) {
            throw new IOException("kernel selection blocked: " + selection.reason);
        }
        if (selection.decision == KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100) {
            launchExperimentalKernel(c, home, home, new File(home, "root"), boot, selection, camera);
            return;
        }
        if (selection.experimentalRejected) {
            Log.w(TAG, "experimental kernel rejected (" + selection.reason
                    + "); using verified production kernel");
        }
        java.util.List<String> extra = lines(new File(home, "ikernel.args"));
        Integer override = overridePort(extra);
        int port = override != null ? override : freePorts();
        String ikernel = c.getApplicationInfo().nativeLibraryDir + "/libikernel.so";
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add(ikernel);
        cmd.add("--root");
        cmd.add(new File(home, "root").getPath());
        cmd.add("--battery-socket");
        cmd.add(BatteryLink.socketPath(c).getPath());
        cmd.add("--torch-socket");
        cmd.add(TorchLink.socketPath(c).getPath());
        cmd.add("--wifi-socket");
        cmd.add(WifiLink.socketPath(c).getPath());
        // R117.1.3.1: minimal Host BluetoothLink endpoint. The kernel still checks its own
        // iPhone14,7 / 24B156 gate; passing this argument does not enable H4 on 22G100.
        boolean hostDevice = Device.current(c) == Device.IOS18 && BluetoothLink.supported(c);
        if ((hostDevice || BluetoothBuildProfile.hostAllowed(c)) && BluetoothLink.supported(c)
                && BluetoothBuildProfile.hostAllowed(c)) {
            File bluetoothSocket = BluetoothLink.path(c);
            if (bluetoothSocket.isAbsolute()) {
                cmd.add("--bluetooth-socket");
                cmd.add(bluetoothSocket.getPath());
            }
        }
        // Hardware rendering, where the GPU's host starts.
        PhoneDisplay display = null;
        android.content.SharedPreferences prefs = c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE);
        int quality = prefs.getInt(PhoneDisplay.SCALE, 3);
        // 只在启动时读取一次，保证内核与 GPU 使用同一个分辨率（含宿主机物理比例与导航栏扣除）。
        try {
            display = Device.phoneDisplay(c,
                    prefs.getInt(PhoneDisplay.WIDTH, Device.displayDefaultPoints(c)), quality).effective(extra);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid phone display option", e);
        }
        // Use the resolved scale, including Battery Saver and command-line overrides.
        // A pre-upgrade installation may have an untracked cache at either scale.
        int scale = display == null ? 3 : display.scale;
        int previous = prefs.getInt("boot-scale", 0);
        if (previous != scale) {
            if (PhoneDisplay.refreshScale(new File(home, "root"), previous, scale))
                prefs.edit().putInt("boot-scale", scale).commit();
            else Log.w(TAG, "could not refresh MobileGestalt scale");
        }
        if (display != null && !PhoneDisplay.overrides(extra)) {
            cmd.add("--phone-display");
            cmd.add(display.spec());
        }
        java.util.List<String> gpu = Gpu.start(c, home, display, camera);
        cmd.addAll(gpu);
        boolean cpuDisplay = gpu.isEmpty() || gpu.contains("--gpu-only");
        if (cpuDisplay) {
            // Drawn on the CPU there are no GPU options, --refresh included: Settings' refresh
            // rate is passed here, so that it holds for either way of drawing.
            int limited = Gpu.limitedRate(c);
            if (limited > 0) {
                cmd.add("--refresh");
                cmd.add(String.valueOf(limited));
            }
        }
        if (cpuDisplay) {
            // Drawn on the CPU, going Home from an app can abort backboardd ("found !=
            // slist->end ()", push_surface, ogl-context.cpp, under
            // CA::OGL::AsynchronousNode::retain_surface), and SpringBoard starts again. It
            // depends on timing: a Pixel 6 whose shared cache traps on few PAC instructions
            // aborts every time, the same phone kept busy does not. Without Core Animation's
            // asynchronous layers the path is not taken. Like the GPU's options this is a
            // --system-env: one of ikernel's 16, given to every program whatever --only
            // names, and replaced by a later one of the same name in ikernel.args.
            cmd.add("--system-env");
            cmd.add("CA_DISABLE_ASYNCHRONOUS=1");
        }
        if (override == null && port != PanelLink.PORT) {
            cmd.add("--panel-port");
            cmd.add(String.valueOf(port));
        }
        cmd.addAll(extra);
        boolean requestsGpu = BootStats.requestsGpu(cmd);
        Locales.apply(c, new File(home, "root"));  // Android's languages, region, clock format
        // R117.6: keep VideoToolbox sessions for Guest videocodecd/Photos playback on the
        // Android hardware decoder. Only tell the kernel when the host socket is live, so
        // a missing decoder never replaces the guest's built-in factory.
        closeVideo();
        if (Device.current(c) == Device.IOS18)
            video = VideoDecoderLink.forBoot(home, new java.util.ArrayList<>(
                    java.util.Collections.singletonList("--avc-decoder")), false);
        boolean avcDecoder = video != null;
        if (avcDecoder) cmd.add("--avc-decoder");
        java.util.List<String> program = lines(new File(home, "ikernel.run"));
        if (program.isEmpty()) cmd.add("/sbin/launchd"); else cmd.addAll(program);
        File ended = new File(home, "ikernel.reboot");
        ended.delete();  // what an earlier system said as it ended
        final int thisBoot = generation;
        try {
            process = new ProcessBuilder(cmd)
                    .directory(home)
                    .redirectErrorStream(true)
                    .redirectOutput(new File(home, "ikernel.log"))
                    .start();
            synchronized (boot) {
                boot.launched = android.os.SystemClock.elapsedRealtime();
                boot.child = process;
                boot.gpu = requestsGpu;
                boot.serviceGpu = gpu.contains("--gpu-only");
            }
            ExitReport.watch(c, process);
            panelPort = port;
            savePort(c, port);
            CameraVideoGallery.start(c, home);
            Log.i(TAG, "booted: " + ikernel);
            watchEnd(c.getApplicationContext(), process, ended, thisBoot);
        } catch (IOException e) {
            closeVideo();
            throw e;
        }
    }

    /** Reattaches decoder bridge and media watcher to a Guest boot started by an earlier process. */
    private static void attachVideoSupport(Context c, File home) {
        if (Device.current(c) != Device.IOS18) return;
        if (video == null) video = VideoDecoderLink.reattach(home, false);
        CameraVideoGallery.start(c, home);
    }

    private static void closeVideo() {
        if (video != null) {
            video.close();
            video = null;
        }
    }

    private static String signerCertSha256(Context c) {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(
                    c.getPackageName(), android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
            byte[] cert = null;
            if (android.os.Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
                android.content.pm.Signature[] arr = pi.signingInfo.getApkContentsSigners();
                if (arr != null && arr.length > 0) cert = arr[0].toByteArray();
            }
            if (cert == null && pi.signatures != null && pi.signatures.length > 0)
                cert = pi.signatures[0].toByteArray();
            return cert == null ? "" : HostRuntimeHash.sha256Hex(cert);
        } catch (Exception e) {
            return "";
        }
    }

    private static ExperimentalIntegrationController.Request experimentalRequest(Context c, File home) {
        return experimentalRequest(c, home, new File(home, "root"));
    }

    private static ExperimentalIntegrationController.Request experimentalRequest(Context c, File home,
                                                                                File guestRoot) {
        ExperimentalIntegrationController.Request r = new ExperimentalIntegrationController.Request();
        r.ios18Dir = home;
        r.guestRoot = guestRoot;
        r.deviceSerial = deviceSerial(c, home);
        r.hostApk = new File(c.getApplicationInfo().sourceDir);
        String libDir = c.getApplicationInfo().nativeLibraryDir;
        r.nativeLibraryDir = new File(libDir);
        r.productionKernel = new File(libDir, ExperimentalKernelStore.PRODUCTION_NAME);
        // Independent package-managed Experimental Kernel location; production
        // libikernel.so is never overwritten or copied over.
        r.experimentalKernel = ExperimentalKernelStore.target(new File(libDir));
        r.manifestPublicKey = null; // use compile-time embedded public key
        r.packageName = c.getPackageName();
        r.versionName = "";
        r.versionCode = -1;
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(
                    c.getPackageName(), 0);
            r.versionCode = (int) pi.versionCode;
            r.versionName = pi.versionName == null ? "" : pi.versionName;
        } catch (Exception ignored) { }
        r.signerCertSha256 = signerCertSha256(c);
        r.ownerKeyConfigured = ApprovedBuildHashes.OWNER_KEY_CONFIGURED;
        r.ownerPublicKey = null;
        r.nowEpochSeconds = System.currentTimeMillis() / 1000L;
        r.sessionId = "app-" + r.nowEpochSeconds;
        r.procRoot = new File("/proc");
        return r;
    }

    /**
     * Runs the independent Experimental22G100 binary with fixed, whitelisted
     * args only. It never reads ikernel.args / ikernel.run and never passes
     * -e, --system-env, --guest-env or --bluetooth-socket. Post-start process
     * identity (/proc/pid/exe, uid, starttime, SHA-256) must match.
     */
    /**
     * R117.1.4F test-path boot: validates the signed test manifest and launches the
     * Experimental Kernel against files/ios18/experimental-test-root. The original
     * Production root is never modified. Fails closed on any admission error.
     */
    private static State bootExperimentalTest(Context c, File home) {
        if (panelAnswers()) {
            lastFailure = "production panel still answers; refusing experimental test boot";
            Log.e(TAG, lastFailure);
            return State.FAILED;
        }
        final File testRoot = new File(home, "experimental-test-root");
        final File testHome = new File(home, "experimental-test-home");
        if (!new File(testRoot, "sbin/launchd").exists()) {
            lastFailure = "experimental test root missing launchd";
            Log.e(TAG, lastFailure);
            return State.FAILED;
        }
        if (!testHome.isDirectory() && !testHome.mkdirs()) {
            lastFailure = "experimental test home could not be created";
            Log.e(TAG, lastFailure);
            return State.FAILED;
        }
        File rootLink = new File(testHome, "root");
        if (!rootLink.exists()) {
            try {
                Os.symlink("../experimental-test-root", rootLink.getPath());
            } catch (ErrnoException e) {
                lastFailure = "experimental test home root link failed: " + e;
                Log.e(TAG, lastFailure);
                return State.FAILED;
            }
        }
        boolean camera = c.getSharedPreferences("panel", Context.MODE_PRIVATE)
                .getBoolean(CameraLink.ENABLED, true);
        BootStats b = new BootStats(android.os.SystemClock.elapsedRealtime(), DisplayLink.frames());
        synchronized (bootLock) {
            ++generation;
            stats = b;
        }
        lastFailure = null;
        ExperimentalIntegrationController.Outcome sel =
                ExperimentalIntegrationController.evaluate(experimentalRequest(c, home, testRoot));
        Log.i(TAG, "experimental test admission decision=" + sel.decision + " reason=" + sel.reason
                + " trust=" + sel.manifestTrustError + " kernel=" + sel.kernelVerifyError
                + " test_manifest=" + sel.testManifestAdmission + " test_error=" + sel.testAdmissionError
                + " generation=" + sel.testGeneration);
        if (sel.decision != KernelSelectionPolicy.Decision.RUN_EXPERIMENTAL_22G100
                || sel.selectedKernel == null || !sel.testManifestAdmission) {
            lastFailure = "experimental test admission rejected: " + sel.reason
                    + " trust=" + sel.manifestTrustError + " test=" + sel.testAdmissionError
                    + " kernel=" + sel.kernelVerifyError;
            Log.e(TAG, lastFailure);
            return State.FAILED;
        }
        try {
            CameraControl.recordBoot(c, camera);
            launchExperimentalKernel(c, home, testHome, testRoot, b, sel, camera);
            return State.RUNNING;
        } catch (IOException e) {
            lastFailure = "experimental test launch failed: " + e.getMessage();
            Log.e(TAG, lastFailure, e);
            return State.FAILED;
        }
    }

    /** Reads the device serial for manifest binding; falls back to deployment file. */
    private static String deviceSerial(Context c, File home) {
        String s = "";
        try {
            s = android.os.Build.getSerial();
        } catch (Throwable ignored) { }
        if (s == null || s.isEmpty() || "unknown".equalsIgnoreCase(s)) {
            try {
                s = HostRuntimeHash.readText(new File(home, "device-serial.txt"), 128);
            } catch (Exception e) {
                s = "";
            }
        }
        return s == null ? "" : s.trim();
    }

    /**
     * Runs the independent Experimental22G100 binary with fixed, whitelisted
     * args only. It never reads ikernel.args / ikernel.run and never passes
     * -e, --guest-env or --bluetooth-socket. The five fixed GPU/Core Animation
     * --system-env values emitted by Gpu.start() are passed through after an
     * exact allowlist check; unknown values are dropped. Post-start process
     * identity (/proc/pid/exe, uid, starttime, SHA-256) must match.
     */
    private static final java.util.Set<String> EXPERIMENTAL_GPU_SYSTEM_ENV =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "CA_DISABLE_PRECOMPILED_PIPELINES=1",
                    "CA_DISABLE_COMPRESSED_CG_IMAGES=1",
                    "RB_DISABLE_GPU=1",
                    "CA_DISABLE_COMPUTE_BLUR=1",
                    "CA_DISABLE_BACKDROP_COMPUTE=1"));

    /** R117.1.4G: keep only approved GPU --system-env pairs from Gpu.start(). */
    static java.util.List<String> experimentalGpuOptions(java.util.List<String> gpu) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (int i = 0; i < gpu.size(); i++) {
            String a = gpu.get(i);
            if ("--system-env".equals(a)) {
                if (i + 1 < gpu.size()
                        && EXPERIMENTAL_GPU_SYSTEM_ENV.contains(gpu.get(i + 1))) {
                    out.add(a);
                    out.add(gpu.get(++i));
                } else if (i + 1 < gpu.size() && !gpu.get(i + 1).startsWith("--")) {
                    i++;
                }
                continue;
            }
            if ("--bluetooth-socket".equals(a) || "-e".equals(a)
                    || "--guest-env".equals(a)) {
                if (i + 1 < gpu.size() && !gpu.get(i + 1).startsWith("--")) i++;
                continue;
            }
            out.add(a);
        }
        return out;
    }

    private static void launchExperimentalKernel(Context c, File home, File runHome, File guestRoot,
                                                 BootStats boot,
                                                 ExperimentalIntegrationController.Outcome sel,
                                                 boolean camera)
            throws IOException {
        String libDir = c.getApplicationInfo().nativeLibraryDir;
        ExperimentalKernelStore.Verify kv =
                ExperimentalKernelStore.verify(new File(libDir), sel.experimentalKernelSha);
        if (!kv.ok) {
            recordExperimentalLaunchFailure(home, "kernel_verify:" + kv.detail);
            throw new IOException("experimental kernel verify failed: " + kv.detail);
        }
        File candidate = sel.selectedKernel != null
                ? sel.selectedKernel : ExperimentalKernelStore.target(new File(libDir));
        String exp = candidate.getCanonicalPath();
        if (!exp.equals(ExperimentalKernelStore.target(new File(libDir)).getCanonicalPath())
                || exp.equals(new File(libDir, ExperimentalKernelStore.PRODUCTION_NAME).getCanonicalPath())) {
            recordExperimentalLaunchFailure(home, "kernel_path_invalid");
            throw new IOException("experimental kernel path invalid");
        }
        int port = freePorts();
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add(exp);
        cmd.add("--root");
        cmd.add(guestRoot.getPath());
        cmd.add("--battery-socket");
        cmd.add(BatteryLink.socketPath(c).getPath());
        cmd.add("--torch-socket");
        cmd.add(TorchLink.socketPath(c).getPath());
        cmd.add("--wifi-socket");
        cmd.add(WifiLink.socketPath(c).getPath());
        cmd.add("--panel-port");
        cmd.add(String.valueOf(port));
        // R117.1.4E found the experimental launch lacked display/GPU options.
        // Add only the minimal display/GPU arguments already in the production
        // path and allowed by experimental_arguments.cpp; no bluetooth socket.
        PhoneDisplay display = null;
        android.content.SharedPreferences prefs = c.getSharedPreferences(PhoneDisplay.PREFS,
                Context.MODE_PRIVATE);
        int quality = prefs.getInt(PhoneDisplay.SCALE, 3);
        try {
            display = Device.phoneDisplay(c,
                    prefs.getInt(PhoneDisplay.WIDTH, Device.displayDefaultPoints(c)), quality)
                    .effective(new java.util.ArrayList<String>());
        } catch (IllegalArgumentException e) {
            recordExperimentalLaunchFailure(home, "display_options:" + e.getMessage());
            throw new IOException("Invalid phone display option", e);
        }
        if (display != null) {
            cmd.add("--phone-display");
            cmd.add(display.spec());
        }
        java.util.List<String> gpu = Gpu.start(c, runHome, display, camera);
        // R117.1.4G: pass only the fixed GPU/Core Animation --system-env values
        // already emitted by Gpu.start(); never add arbitrary env or sockets.
        cmd.addAll(experimentalGpuOptions(gpu));
        cmd.add("--host-apk");
        cmd.add(c.getApplicationInfo().sourceDir);
        cmd.add("/sbin/launchd");
        File outLog = new File(runHome, runHome.equals(home) ? "ikernel.log" : "ikernel-exp.log");
        File ended = new File(runHome, "ikernel.reboot");
        ended.delete();
        writeExperimentalArgv(home, cmd);
        final int thisBoot = generation;
        Process p = new ProcessBuilder(cmd)
                .directory(runHome)
                .redirectErrorStream(true)
                .redirectOutput(outLog)
                .start();
        try {
            String expectedExe = new File(exp).getCanonicalPath();
            int launchedPid = processPid(p, expectedExe);
            HostRuntimeHash.ProcessIdentity id = HostRuntimeHash.capture(launchedPid, new File("/proc"));
            int myUid = android.os.Process.myUid();
            boolean ours = id != null && id.isValid() && id.uid == myUid
                    && expectedExe.equals(id.realPath)
                    && id.sha256.equals(sel.experimentalKernelSha);
            if (!ours || !p.isAlive()) {
                if (ours) {
                    HostRuntimeHash.ProcessIdentity verified =
                            HostRuntimeHash.capture(launchedPid, new File("/proc"));
                    if (HostRuntimeHash.matches(id, verified)) {
                        android.os.Process.killProcess((int) id.pid);
                    }
                }
                p.destroyForcibly();
                recordExperimentalLaunchFailure(home, "process_identity_mismatch");
                throw new IOException("experimental process identity mismatch");
            }
            File record = new File(home, "experiment-process.record");
            HostRuntimeHash.writeProcessRecord(record, id);
            managedExperimental = id;
            managedExperimentalRecord = record;
            synchronized (boot) {
                boot.launched = android.os.SystemClock.elapsedRealtime();
                boot.child = p;
                boot.gpu = BootStats.requestsGpu(cmd);
                boot.serviceGpu = gpu.contains("--gpu-only");
            }
            process = p;
            ExitReport.watch(c, p);
            panelPort = port;
            savePort(c, port);
            Log.i(TAG, "booted experimental: " + exp + " sha256=" + id.sha256
                    + " root=" + guestRoot.getPath());
            watchEnd(c.getApplicationContext(), p, ended, thisBoot);
        } catch (IOException e) {
            try { p.destroyForcibly(); } catch (Exception ignored) { }
            recordExperimentalLaunchFailure(home, "launch_io:" + e.getMessage());
            throw e;
        }
    }

    private static void writeExperimentalArgv(File home, java.util.List<String> cmd) {
        try {
            File log = new File(home, "experiment-launch-argv.log");
            StringBuilder b = new StringBuilder("event=experimental_launch_argv");
            for (String a : cmd) b.append(" arg=").append(a);
            b.append("\n");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(log, true)) {
                out.write(b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        } catch (Exception ignored) { }
    }

    private static void recordExperimentalLaunchFailure(File home, String reason) {
        try {
            if (home == null) return;
            File log = new File(home, "experiment-launch-failures.log");
            String line = "event=experimental_launch_failed reason=" + reason
                    + " t=" + android.os.SystemClock.elapsedRealtime() + "\n";
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(log, true)) {
                out.write(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        } catch (Exception ignored) { }
    }

    private static void killManagedExperimental(File home) {
        File rec = home != null ? new File(home, "experiment-process.record") : managedExperimentalRecord;
        HostRuntimeHash.ProcessIdentity id = rec != null && rec.isFile()
                ? HostRuntimeHash.readProcessRecord(rec) : managedExperimental;
        if (id != null && HostRuntimeHash.verify(id, new File("/proc"))) {
            android.os.Process.killProcess((int) id.pid);
            long deadline = android.os.SystemClock.uptimeMillis() + 3000;
            while (new File("/proc/" + id.pid).exists()
                    && android.os.SystemClock.uptimeMillis() < deadline) {
                try { Thread.sleep(50); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); break;
                }
            }
        }
        managedExperimental = null;
        if (rec != null && rec.exists()) rec.delete();
    }

    private static State bootGuardFailed(Context c, BootStats boot, String detail) {
        if (boot != null) synchronized (boot) { boot.failed = true; }
        ExitReport.save(c, 0, 0, 0);
        lastFailure = detail == null || detail.isEmpty() ? "boot guard refused startup" : detail;
        Log.e(TAG, "boot guard refused startup: " + lastFailure);
        return State.FAILED;
    }

    /**
     * Whether the system now running is the one this app process started: boot did not find
     * one already (another app process's, which outlives this one's watching).
     */
    static boolean started() {
        return process != null;
    }

    /** The boot this is: a watcher reports only while its own is still the latest. */
    static int generation() {
        return generation;
    }

    /** Reports on a boot that ended, unless a later one has begun meanwhile. */
    static void report(int boot, Runnable report) {
        synchronized (bootLock) {  // a boot cannot begin between the check and the report
            if (boot == generation) report.run();
        }
    }

    /**
     * Whether the system this app process started has ended: its first process, the one that
     * runs launchd. False while it runs, and when this process did not start it (a system
     * booted earlier, by another app process, still runs: boot found its panel).
     */
    static boolean ended() {
        Process p = process;  // one read: a device switch clears the field meanwhile
        return p != null && !p.isAlive();
    }

    /**
     * The last word the log has on why a boot ended: the guest process that trapped or was
     * signalled (ikernel writes "guest breakpoint", or launchd "exits, status"), a panic, an
     * abort. Null when the end of the log says nothing of the kind. Only the end: a boot that
     * fails writes the reason last, and the log of a long run is large (64 KiB read).
     */
    static String why(Context c) {
        File log = new File(home(c), "experimental-test-home/ikernel-exp.log");
        if (!log.isFile()) log = new File(home(c), "ikernel.log");
        final int tail = 64 * 1024;
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(log, "r")) {
            long from = Math.max(0, f.length() - tail);
            f.seek(from);
            byte[] b = new byte[(int) (f.length() - from)];
            f.readFully(b);
            String[] lines = new String(b, java.nio.charset.StandardCharsets.UTF_8).split("\n");
            String recent = null;
            for (int i = lines.length - 1; i >= 0; i--) {
                String line = lines[i].trim();
                if (line.isEmpty()) continue;
                if (!(line.contains("guest breakpoint") || line.contains("exits, status")
                        || line.contains("panic") || line.contains("abort")))
                    continue;
                // The system's own end is launchd's: a daemon that aborted and was started again
                // before it says nothing of why this boot stopped.
                if (line.contains("launchd") || line.contains("pid 1 "))
                    return shorten(line);
                if (recent == null) recent = line;
            }
            // Nothing of launchd's: the last failure in the log, and said to be just that.
            return recent == null ? null : shorten("last log: " + recent);
        } catch (IOException e) {
            Log.w(TAG, "cannot read the end of " + log, e);
        }
        return null;
    }

    private static String shorten(String line) {
        return line.length() > 200 ? line.substring(0, 200) : line;
    }

    /**
     * For debugging, two files beside the root, absent normally, one argument per line:
     * ikernel.args, options for ikernel (tracing and the like), and ikernel.run, a guest
     * program and its arguments to run instead of launchd (a test, in the app's sandbox).
     * (A third, gpu-host.args, is the GPU's host's: Gpu.)
     */
    static java.util.List<String> lines(File f) {
        java.util.List<String> args = new java.util.ArrayList<>();
        if (!f.exists()) return args;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            for (String line; (line = r.readLine()) != null; )
                if (!line.trim().isEmpty()) args.add(line.trim());
        } catch (IOException e) {
            Log.w(TAG, "cannot read " + f, e);
        }
        return args;
    }

    /**
     * Makes the app another device: the one that runs is powered off and the choice is kept,
     * both under boot's lock, so a boot asked for meanwhile (an activity that came back while
     * the switch ran) waits and then starts the new device, never the old one again, and
     * never takes the old one's last moments for the new one running.
     */
    static synchronized boolean switchTo(Context c, Device d) {
        try {
            return switchTo(c, d, null);
        } catch (PanelProbeException e) {
            // Internal callers (deleteSystem, restartPhone) must not die with an uncaught
            // exception on their worker thread; they see the switch did not happen.
            Log.w(TAG, "device switch refused: " + e.getMessage()
                    + (d == null ? "" : " target=" + d.model));
            return false;
        }
    }

    /**
     * Blocking device switch, for worker threads only. SettingsActivity runs this through
     * DeviceSwitchCoordinator; deleteSystem and restartPhone already run off the UI thread.
     * The panel probe performs a blocking Socket.connect/read, which Android rejects with
     * NetworkOnMainThreadException on the main thread, so that misuse fails fast here.
     *
     * <p>R118-C-FIX-03: the old panel is probed BEFORE anything is stopped. Only an explicit
     * RESPONDED or a clean PEER_DISCONNECTED allows the switch to continue; TIMEOUT,
     * PROTOCOL_ERROR, CONNECTION_REFUSED, IO_ERROR and CANCELLED stop here with
     * Device.current/files/device untouched and Device.select never called.
     *
     * @param cancelled checked before the old guest is stopped; once killAll begins the
     *                  switch is committed and always finishes persisting the selection so
     *                  files/device and the stopped/running guest never disagree.
     * @return true when the target was persisted, false when cancelled before committing.
     * @throws PanelProbeException when the panel probe did not permit the switch.
     */
    static synchronized boolean switchTo(Context c, Device d, java.util.function.BooleanSupplier cancelled)
            throws PanelProbeException {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            throw new IllegalStateException("Kernel.switchTo must run off the main thread");
        if (c == null) throw new IllegalArgumentException("missing context for device switch");
        Device target = Device.forModel(d == null ? null : d.model);
        if (target == null) throw new IllegalArgumentException("unknown device: " + d);
        if (cancelled != null && cancelled.getAsBoolean()) return false;
        if (process == null) panelPort = savedPort(c);
        final int port = panelPort;
        DeviceSwitchFlow.Backend backend = new DeviceSwitchFlow.Backend() {
            @Override public PanelProbeResult probe(int p, java.util.function.BooleanSupplier cancel) {
                PanelProbeResult result = PanelProbe.probe(p, PanelProbe.POWER, cancel);
                Log.i(TAG, "panel probe before device switch to " + target.model + ": " + result);
                return result;
            }
            @Override public void stopOldGuest() {
                BackgroundService.stop();
                ExitReport.finish();
                killAll(home(c));
                stats = null;
                process = null;
            }
            @Override public boolean panelStillServing() {
                PanelProbeResult result = PanelProbe.probe(port);
                if (result != PanelProbeResult.RESPONDED) {
                    Log.i(TAG, "old panel link " + result + " after stopping; persisting " + target.model);
                }
                return result == PanelProbeResult.RESPONDED;
            }
            @Override public long uptimeMillis() { return android.os.SystemClock.uptimeMillis(); }
            @Override public void sleep(long millis) { android.os.SystemClock.sleep(millis); }
            @Override public void select(Device t) { Device.select(c, t); }
            @Override public boolean currentIs(Device t) { return Device.current(c) == t; }
        };
        // The processes are ending, not ended: until the old system's panel link is gone a
        // boot would take it for a running system of the new device and start nothing.
        return DeviceSwitchFlow.run(port, target, cancelled, PANEL_GONE_MS, backend);
    }

    /** Where a deleted system goes until it is all deleted (deleteSystem, finishDeleting). */
    static File trash(Context c) {
        return new File(c.getFilesDir(), "deleting");
    }

    /**
     * Takes a device's system away (tiann/iDroid#1291): its root, with the apps and data on
     * it, and what is left of a download or an install, so that the device has no firmware
     * again. The device's settings and logs stay. A system that runs is powered off first.
     * All of it is moved aside under boot's lock, so a boot asked for meanwhile finds no
     * firmware; finishDeleting then frees the storage. Returns whether all of it moved.
     */
    static synchronized boolean deleteSystem(Context c, Device d) {
        if (d == Device.current(c) && !switchTo(c, d)) return false;
        File home = d.home(c), trash = trash(c);
        trash.mkdirs();
        boolean moved = true;
        for (String name : new String[] {"root", "root.new", "firmware", "pending-shares"}) {
            File f = new File(home, name);
            if (!f.exists()) continue;
            File to = new File(trash, d.model + "-" + name + "-" + System.nanoTime());
            if (!f.renameTo(to)) {
                Log.w(TAG, "cannot move " + f + " aside");
                moved = false;
            }
        }
        return moved;
    }

    /** Deletes what deleteSystem moved aside, a deletion an ended app left too; returns whether all is gone. */
    static boolean finishDeleting(Context c) {
        return FirmwareInstall.deleteTree(trash(c));
    }

    /** Restart the running iPhone, for the same device, even if its activity goes away while the guest stops. */
    static synchronized void restartPhone(Context c) {
        if (!hasFirmware(c)) return;
        if (!switchTo(c, Device.current(c))) return;
        boot(c);
    }

    /** What the activity on screen does when iOS ends itself (MainActivity). */
    interface EndListener {
        /** Called on no particular thread; the system is off and, for a restart, not yet booted. */
        void onEnd(boolean restart);
    }

    /** The activity on screen's, or null: then a restart boots here, and the next start shows it. */
    static volatile EndListener onEnd;

    /** launchd's exit status after reboot() (kernel/bsd_misc.cpp), when ikernel.reboot is missing. */
    private static final int HALT_STATUS = 'H', RESTART_STATUS = 'R';

    /**
     * iOS's shut down and restart (tiann/iDroid#264): launchd ends them with reboot(), which
     * ikernel answers by writing ikernel.reboot beside the root ("halt" or "restart"), and
     * ending launchd's process with status 'H' or 'R'. If the boot that started `p` is still
     * the latest, under the lock a boot and a watcher's report share, its end is taken as
     * intended: the marker is consumed, the boot's generation moves on (so the boot watcher
     * does not report it as a failure), and the system is shut down. Then the activity on
     * screen is told (onEnd): it closes for a shut down, and boots again and recreates its
     * links (new ports) for a restart.
     */
    private static void watchEnd(Context c, Process p, File ended, int boot) {
        Thread t = new Thread(() -> {
            try {
                p.waitFor();
            } catch (InterruptedException e) {
                return;
            }
            boolean restart;
            synchronized (bootLock) {
                if (boot != generation) return;  // a later boot owns the marker and the screen
                String how = null;
                try {
                    how = new String(java.nio.file.Files.readAllBytes(ended.toPath()),
                            java.nio.charset.StandardCharsets.US_ASCII).trim();
                } catch (IOException e) {
                    // none: the status says it, or the system ended otherwise
                }
                ended.delete();
                int status = p.exitValue();
                if ("restart".equals(how) || (how == null && status == RESTART_STATUS)) restart = true;
                else if ("halt".equals(how) || (how == null && status == HALT_STATUS)) restart = false;
                else return;  // killed, crashed, or stopped by the app: the boot watcher's to report
                ++generation;  // this boot's end is no failure
                Log.i(TAG, "iOS ended itself: " + (restart ? "restart" : "shut down"));
            }
            shutdown();
            EndListener l = onEnd;
            if (l != null) l.onEnd(restart);
            else if (restart) boot(c);
        }, "ikernel-end");
        t.setDaemon(true);
        t.start();
    }

    /** Powers the phone off: ends every guest process. */
    static synchronized void shutdown() {
        BackgroundService.stop();
        ExitReport.finish();
        TorchLink.turnOff();
        killAll(managedExperimentalRecord != null ? managedExperimentalRecord.getParentFile() : null);
        stats = null;
        process = null;
    }

    /**
     * Does a system serve the panel link? A connection alone does not say so: another
     * program may listen on the port (a Frida server's default is 27042, #114), and taken
     * for a running system it left the screen black with nothing booted. A panel sends its
     * power state, 'IDPW', to a client at once (kernel/hostlink.cpp, serve_client).
     */
    private static boolean panelAnswers() {
        return PanelProbe.probe(panelPort) == PanelProbeResult.RESPONDED;
    }

    /**
     * Effective `--panel-port` from ikernel.args (last value wins, matching kernel/main.cpp),
     * or null when absent. Preserves 0 (disabled).
     */
    private static Integer overridePort(java.util.List<String> args) {
        Integer port = null;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (!arg.startsWith("-")) break;
            if ("--panel-port".equals(arg) && i + 1 < args.size()) {
                try {
                    int p = Integer.parseInt(args.get(++i));
                    port = p > 0 && p < 65535 ? p : 0;
                } catch (NumberFormatException e) {
                    port = 0;
                }
            } else if (i + 1 < args.size()) {
                i++;  // every ikernel option takes one value
            }
        }
        return port;
    }

    /**
     * The port for a boot's panel link: PanelLink.PORT where it and the one after it (the
     * speaker's) can be bound, else the first such pair after them. The system killAll just
     * ended may hold its sockets a moment longer, so the usual pair is given a second.
     */
    private static int freePorts() {
        long deadline = android.os.SystemClock.uptimeMillis() + 1000;
        while (!canBind(PanelLink.PORT) || !canBind(PanelLink.PORT + 1)) {
            if (android.os.SystemClock.uptimeMillis() < deadline) {
                android.os.SystemClock.sleep(50);
                continue;
            }
            for (int port = PanelLink.PORT + 2; port < PanelLink.PORT + 34; port += 2) {
                if (canBind(port) && canBind(port + 1)) {
                    Log.w(TAG, "another program has port " + PanelLink.PORT + ": the panel link on " + port);
                    return port;
                }
            }
            break;  // none: as before, and ikernel.log says that it cannot listen
        }
        return PanelLink.PORT;
    }

    private static boolean canBind(int port) {
        try (java.net.ServerSocket s = new java.net.ServerSocket()) {
            s.setReuseAddress(true);  // as ikernel binds it (SO_REUSEADDR)
            s.bind(new InetSocketAddress("127.0.0.1", port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** The port the device's running system was booted with: kept for a later app process. */
    private static File portFile(Context c) {
        return new File(home(c), "panel.port");
    }

    private static int savedPort(Context c) {
        java.util.List<String> saved = lines(portFile(c));
        try {
            int port = saved.isEmpty() ? PanelLink.PORT : Integer.parseInt(saved.get(0));
            return port >= 0 && port < 65535 ? port : PanelLink.PORT;
        } catch (NumberFormatException e) {
            return PanelLink.PORT;
        }
    }

    private static void savePort(Context c, int port) {
        File f = portFile(c);
        if (port == PanelLink.PORT) {
            f.delete();
            return;
        }
        try (java.io.FileWriter w = new java.io.FileWriter(f)) {
            w.write(port + "\n");
        } catch (IOException e) {
            Log.w(TAG, "cannot keep the panel link's port", e);
        }
    }

    /**
     * Every guest process is an ikernel process of this app (others are not visible in
     * /proc); the GPU's host and its helpers go with them.
     */
    /**
     * Ends what a boot left: iOS's processes at once, then the GPU's host with SIGTERM, which it
     * takes as a quiesce, writing its pipeline cache, so the next boot does not compile again what
     * this one did (seconds of stalls on a driver whose creates are slow). A host that has not
     * ended in HOST_EXIT_MS is killed. Not on the main thread: boot's callers run it on their own.
     */
    private static void killAll(File home) {
        closeVideo();
        CameraVideoGallery.stop();
        killManagedExperimental(home);
        long began = android.os.SystemClock.uptimeMillis();
        File[] entries = new File("/proc").listFiles();
        if (entries == null) return;
        int self = android.os.Process.myPid();
        int uid = android.os.Process.myUid();
        int mine = 0;
        java.util.List<Integer> hosts = new java.util.ArrayList<>();
        for (File e : entries) {
            int pid;
            try {
                pid = Integer.parseInt(e.getName());
            } catch (NumberFormatException x) {
                continue;
            }
            if (pid == self) continue;
            // A phone's /proc holds a thousand entries and most are other apps' processes: their
            // exe cannot be read (EACCES), so a readlink at each is a refused permission check,
            // and on a phone that is most of what this scan costs (AGENTS.md: seconds). The
            // owner of the directory is the process's uid: one stat, which never looks at the
            // exe, tells whose it is, and only this app's - ikernel's, the GPU host's - go on.
            try {
                if (Os.stat(e.getPath()).st_uid != uid) continue;
            } catch (ErrnoException x) {
                continue;
            }
            ++mine;
            try {
                String exe = Os.readlink("/proc/" + pid + "/exe");
                if (exe.endsWith("/libikernel.so")) {
                    android.os.Process.killProcess(pid);
                } else if (exe.endsWith("/libikernel_exp22g100.so")) {
                    // Orphaned experimental process from an earlier app crash:
                    // verify full PID/UID/starttime/exe/SHA-256 before killing.
                    try {
                        HostRuntimeHash.ProcessIdentity orphan =
                                HostRuntimeHash.capture(pid, new File("/proc"));
                        if (orphan.uid == uid
                                && orphan.sha256.equals(ApprovedBuildHashes.EXPERIMENTAL_KERNEL_SHA256)) {
                            android.os.Process.killProcess(pid);
                        }
                    } catch (IOException ignored) {
                        // gone or not ours
                    }
                } else if (exe.endsWith("/" + Gpu.HOST)) {
                    hosts.add(pid);
                } else {
                    for (String program : Gpu.PROGRAMS)
                        if (exe.endsWith("/" + program)) android.os.Process.killProcess(pid);
                }
            } catch (ErrnoException x) {
                // not ours, or gone
            }
        }
        // What the scan cost, for a bug report: a phone's /proc is a thousand entries and this
        // used to readlink at nearly every one (AGENTS.md: seconds), so the number says whether
        // the uid check is doing what it is there for. Before the wait below, which is the GPU
        // host's time, not the scan's.
        Log.i(TAG, "killAll: " + entries.length + " entries, " + mine + " ours, "
                + (android.os.SystemClock.uptimeMillis() - began) + " ms");
        for (int pid : hosts) {
            try {
                Os.kill(pid, android.system.OsConstants.SIGTERM);
            } catch (ErrnoException x) {
                // gone
            }
        }
        long deadline = android.os.SystemClock.uptimeMillis() + HOST_EXIT_MS;
        for (int pid : hosts) {
            while (new File("/proc/" + pid).exists() && android.os.SystemClock.uptimeMillis() < deadline) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException x) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (new File("/proc/" + pid).exists()) android.os.Process.killProcess(pid);
        }
    }

    /**
     * How long the GPU's host may take to write its caches and end (killAll): past its own quiesce
     * deadline (2.5 s, gpu-host.cpp's exit_on_sigterm), so that a quiesce that takes its whole
     * time still reaches the last write.
     */
    private static final long HOST_EXIT_MS = 3000;

    /**
     * Finds the just-started experimental child PID without java.lang.Process.pid()
     * (Android's java.lang.Process has no pid() method). Scans /proc for this app's
     * direct child whose exe canonical path equals expectedExe; process identity is
     * then captured and verified by the caller before any record is written.
     */
    private static int processPid(Process p, String expectedExe) throws IOException {
        int my = android.os.Process.myPid();
        int uid = android.os.Process.myUid();
        long deadline = android.os.SystemClock.uptimeMillis() + 2000;
        while (android.os.SystemClock.uptimeMillis() <= deadline) {
            File[] entries = new File("/proc").listFiles();
            if (entries != null) {
                for (File e : entries) {
                    int pid;
                    try {
                        pid = Integer.parseInt(e.getName());
                    } catch (NumberFormatException x) {
                        continue;
                    }
                    if (pid == my) continue;
                    try {
                        if (Os.stat(e.getPath()).st_uid != uid) continue;
                        String exe = Os.readlink("/proc/" + pid + "/exe");
                        String canonical;
                        try {
                            canonical = new File(exe).getCanonicalPath();
                        } catch (IOException x) {
                            canonical = exe;
                        }
                        if (!expectedExe.equals(exe) && !expectedExe.equals(canonical)) continue;
                        String status = HostRuntimeHash.readText(new File(e, "status"), 4096);
                        int ppid = -1;
                        for (String line : status.split("\n")) {
                            if (line.startsWith("PPid:")) {
                                ppid = Integer.parseInt(line.substring(5).trim());
                                break;
                            }
                        }
                        if (ppid == my) return pid;
                    } catch (ErrnoException | IOException | NumberFormatException x) {
                        // gone or not ours
                    }
                }
            }
            if (!p.isAlive()) break;
            try { Thread.sleep(20); } catch (InterruptedException x) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new IOException("process pid unavailable: child exe=" + expectedExe);
    }
}
