// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * This project's own files for iOS's side that the package carries as assets and puts into
 * the root at every boot, so that they are always of the package's build: the speaker's
 * driver (guest/audio, scripts/build-audio.sh), which scripts/install-audio.sh puts there
 * from a computer, the installer and DNS daemons, and the optional camera provider.
 * The app also installs the managed preference for an 8-bit framebuffer.
 */
final class GuestFiles {
    private static final String TAG = "iDroid";

    private GuestFiles() { }

    /**
     * The non-version files every boot puts in place: the speaker's driver, the daemons and
     * their launchd jobs, the 8-bit framebuffer preference and the time zone. Best effort as
     * before; the registry/version refresh and its verification are BootGuard's job.
     */
    static void prepareRoot(Context c, File root) {
        // R117.7: create/remove the microphone FIFOs beside the guest root (files/ios18)
        // before fwprep writes the Camera profile, so cameraCommand sees this boot's state.
        MicLink.prepare(c, root.getParentFile());
        copy(c, "assets/audio/iDroidAudio.driver/", new File(root, "Library/Audio/Plug-Ins/HAL/iDroidAudio.driver"));
        copy(c, "assets/daemons/", new File(root, "usr/libexec"));
        copy(c, "assets/airplay/", new File(root, "System/Library/VideoEncoders"));
        daemonJobs(c, root);
        shallowFramebuffer(root);
        islandFill(c, root);
        timeZone(root);
    }

    /** The libfwprep.so this build runs (the boot guard requires it to exist). */
    static File fwprepBinary(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, "libfwprep.so");
    }

    /** Display path of a diagnostic file, e.g. files/ios18/fwprep-registry.log. */
    static String displayPath(Context c, File f) {
        String base = c.getFilesDir().getPath();
        String path = f.getPath();
        if (path.equals(base)) return "files";
        if (path.startsWith(base + File.separator)) return "files/" + path.substring(base.length() + 1);
        return path;
    }

    static File registryLog(File home) { return new File(home, "fwprep-registry.log"); }

    static File verifyLog(File home) { return new File(home, "fwprep-verify.log"); }

    static File cameraLog(Context c) { return new File(c.getFilesDir(), "fwprep-camera.log"); }

    private static File firmwareTree(Context c) {
        return new File(FirmwareDownload.dir(c), Device.current(c).deviceTree());
    }

    /** `fwprep registry -root ROOT -device MODEL [TREE]`: refresh this root's registry. */
    static java.util.List<String> registryCommand(Context c, File root) {
        java.util.List<String> cmd = new java.util.ArrayList<>(Arrays.asList(
                fwprepBinary(c).getPath(), "registry", "-root", root.getPath(), "-device", Device.current(c).model));
        File tree = firmwareTree(c);
        if (tree.exists()) cmd.add(tree.getPath());
        return cmd;
    }

    /** `fwprep verify -root ROOT -device MODEL -exclaveos`: structural + D93 ExclaveOS asset check at boot. */
    static java.util.List<String> verifyCommand(Context c, File root) {
        return new java.util.ArrayList<>(Arrays.asList(
                fwprepBinary(c).getPath(), "verify", "-root", root.getPath(), "-device", Device.current(c).model, "-exclaveos"));
    }

    /** Camera preparation (best effort): may rewrite the registry's camera services. */
    static void prepareCamera(Context c, File root) {
        camera(c, root);
    }

    // A transient Camera2 failure leaves the installed ISP usable. Rebuild its profile
    // with the last lens inventory so a microphone setting change still takes effect.
    static ProcessBuilder cameraCommand(File fwprep, File root, File provider, File inventory,
                                        org.json.JSONObject lenses, boolean microphone) throws IOException {
        android.util.AtomicFile file = new android.util.AtomicFile(inventory);
        if (lenses != null && lenses.length() != 0) {
            FileOutputStream out = file.startWrite();
            try {
                out.write(lenses.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                file.finishWrite(out);
            } catch (IOException e) {
                file.failWrite(out);
                throw e;
            }
        } else if (!cameraProviderInstalled(root) || !inventory.isFile()) {
            return null;
        }
        ProcessBuilder camera = new ProcessBuilder(fwprep.getPath(), "camera", root.getPath(),
                provider.getPath(), inventory.getPath());
        if (microphone) camera.command().add("-microphone");
        return camera;
    }

    private static boolean cameraProviderInstalled(File root) {
        return new File(root, "System/Library/MediaCapture/H13ISP.mediacapture").isFile()
                || new File(root, "System/Library/MediaCapture/H16ISP.mediacapture").isFile();
    }

    private static void camera(Context c, File root) {
        File staging = new File(c.getFilesDir(), "camera-provider");
        if (copy(c, "assets/camera/", staging) == 0) return;
        File log = cameraLog(c);
        String logPath = displayPath(c, log);
        org.json.JSONObject lenses = null;
        try {
            lenses = CameraLink.capabilities(c);
        } catch (android.hardware.camera2.CameraAccessException | org.json.JSONException | SecurityException e) {
            Log.w(TAG, "cannot refresh camera inventory (see " + logPath + ")", e);
        }
        try {
            // R117.7: expose the firmware Microphone device only when this boot has live
            // MicLink FIFOs; without them Camera.app would stall at audio startup, so the
            // profile keeps the microphone out and video records silently as before.
            ProcessBuilder camera = cameraCommand(fwprepBinary(c), root,
                    new File(staging, "H13ISP.mediacapture"), new File(c.getFilesDir(), "camera-capabilities.json"),
                    lenses, MicLink.available(c));
            if (camera == null) return;
            Process p = camera.redirectErrorStream(true).redirectOutput(log).start();
            if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                Log.w(TAG, "camera preparation timed out (see " + logPath + ")");
                String term = BootGuard.terminate(p);
                if (term == null) Log.w(TAG, "camera preparation child could not be confirmed exited (see " + logPath + ")");
            } else if (p.exitValue() != 0) {
                Log.w(TAG, "camera preparation failed (see " + logPath + ")");
            }
        } catch (IOException | SecurityException e) {
            Log.w(TAG, "cannot prepare camera (see " + logPath + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Log.w(TAG, "camera preparation interrupted (see " + logPath + ")");
        }
    }

    /**
     * Follow Android's time zone. /var/db/timezone/localtime names the zone, as the firmware's
     * own Settings writes it (a link into /var/db/timezone/zoneinfo, which tzinit points at the
     * system's zone data). `fwprep data` makes a Data volume with UTC there; without this the
     * status bar's clock is the phone's less its offset from UTC. Set at every boot, so that a
     * zone Android changed to while the guest was off holds at the next. A zone the firmware's data
     * does not have leaves the link as it is.
     */
    private static void timeZone(File root) {
        String zone = java.util.TimeZone.getDefault().getID();
        if (!zone.matches("[A-Za-z0-9_+-]+(/[A-Za-z0-9_+-]+)*")) return;
        if (!new File(root, "usr/share/zoneinfo.default/" + zone).isFile()) {
            Log.w(TAG, "Guest zone data has no " + zone + ": its time zone stays as it is");
            return;
        }
        String target = "/var/db/timezone/zoneinfo/" + zone;
        setTimeZoneLink(new File(root, "private/var/db/timezone/localtime"), target);
    }

    private static void setTimeZoneLink(File link, String target) {
        try {
            if (target.equals(android.system.Os.readlink(link.getPath()))) return;
        } catch (android.system.ErrnoException e) {
            // No link yet, or not a link: made below.
        }
        try {
            File fresh = new File(link.getPath() + ".new");
            fresh.delete();
            link.getParentFile().mkdirs();
            android.system.Os.symlink(target, fresh.getPath());
            android.system.Os.rename(fresh.getPath(), link.getPath());
        } catch (android.system.ErrnoException e) {
            Log.w(TAG, "cannot set guest time zone at " + link, e);
        }
    }

    /**
     * Core Animation composites into an 8-bit framebuffer: a managed preference of the user,
     * CAEnableDeepFramebuffer false, which `fwprep data` writes into a Data volume it makes, and
     * this into one made before. Without it the firmware's display (extended colour) gets a
     * deep framebuffer, RGB10A8_2P_XR10 with its alpha in a plane of its own, whose pipelines
     * read that plane in place, which a GPU without VK_EXT_attachment_feedback_loop_layout
     * cannot (backboardd aborts), and whose 10-bit words the display shows as 8-bit ones.
     * A file there with the key is left as it is.
     */
    private static void shallowFramebuffer(File root) {
        File f = new File(root, "private/var/Managed Preferences/mobile/.GlobalPreferences.plist");
        String key = "CAEnableDeepFramebuffer";
        try {
            if (f.exists() && new String(readAll(f), java.nio.charset.StandardCharsets.ISO_8859_1).contains(key)) return;
            if (!f.getParentFile().isDirectory() && !f.getParentFile().mkdirs()) throw new IOException("no " + f.getParent());
            String plist = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                    + "<plist version=\"1.0\">\n<dict>\n\t<key>" + key + "</key>\n\t<false/>\n</dict>\n</plist>\n";
            File fresh = new File(f.getPath() + ".new");
            try (OutputStream out = new FileOutputStream(fresh)) {
                out.write(plist.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            fresh.setReadable(true, false);
            if (!fresh.renameTo(f)) throw new IOException("cannot put " + f + " in place");
        } catch (IOException e) {
            Log.w(TAG, "cannot set the framebuffer's depth", e);
        }
    }

    /**
     * Dynamic Island on the island iPhone: SpringBoard only paints the idle pill when
     * SBAlwaysRenderSystemApertureFillOnGPU is true (upstream 6e6ef80 fwprep -island-fill).
     * The Android panel's camera hole is not a physical black cutout in the framebuffer, so
     * without this the island is invisible when no Live Activity is showing. D27 is untouched.
     */
    private static void islandFill(Context c, File root) {
        if (Device.current(c) != Device.IPHONE16PRO) return;
        File f = new File(root, "private/var/Managed Preferences/mobile/com.apple.springboard.plist");
        String key = "SBAlwaysRenderSystemApertureFillOnGPU";
        try {
            if (!f.getParentFile().isDirectory() && !f.getParentFile().mkdirs()) throw new IOException("no " + f.getParent());
            String plist = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                    + "<plist version=\"1.0\">\n<dict>\n\t<key>SBDontLockEver</key>\n\t<true/>\n"
                    + "\t<key>" + key + "</key>\n\t<true/>\n</dict>\n</plist>\n";
            File fresh = new File(f.getPath() + ".new");
            try (OutputStream out = new FileOutputStream(fresh)) {
                out.write(plist.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            fresh.setReadable(true, false);
            if (!fresh.renameTo(f)) throw new IOException("cannot put " + f + " in place");
        } catch (IOException e) {
            Log.w(TAG, "cannot set the Dynamic Island fill preference", e);
        }
    }

    /**
     * fwprep owns the job cache, which a firmware install replaces: `fwprep job` decides what
     * a root needs (an older prune version, a missing stamp, iDroid's jobs, the guest daemons
     * present) and changes nothing where it is current, so it runs before every boot.
     */
    private static void daemonJobs(Context c, File root) {
        if (!new File(root, "System/Library/xpc/launchd.plist").exists()
                && !new File(root, "System/Library/xpc/launchd.plist.orig").exists()) return;
        try {
            File fwprep = fwprepBinary(c);
            if (!fwprep.exists()) {
                Log.w(TAG, "no fwprep in this build: cannot register guest daemons");
                return;
            }
            File log = new File(root.getParentFile(), "fwprep-job.log");
            String logPath = displayPath(c, log);
            Process p = new ProcessBuilder(fwprep.getPath(), "job", "-root", root.getPath())
                    .redirectErrorStream(true)
                    .redirectOutput(log)
                    .start();
            if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                Log.w(TAG, "fwprep job timed out (see " + logPath + ")");
                p.destroy();
            } else if (p.exitValue() != 0) Log.w(TAG, "fwprep job failed (see " + logPath + ")");
        } catch (IOException e) {
            Log.w(TAG, "cannot register guest daemons", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Applies exact POSIX permissions (e.g. 0755 or 0644), propagating errors as IOException. */
    static void chmod(File f, int mode) throws IOException {
        try {
            android.system.Os.chmod(f.getPath(), mode);
        } catch (android.system.ErrnoException e) {
            throw new IOException("chmod " + Integer.toOctalString(mode) + " " + f, e);
        }
    }

    /**
     * The package's files under `prefix` into `to`, where they differ; none: nothing.
     * Returns how many files the package has there (0 also when it cannot be read).
     */
    static int copy(Context c, String prefix, File to) {
        try {
            return BundleAssets.install(
                    new File(c.getApplicationInfo().sourceDir), prefix, to, true, GuestFiles::chmod);
        } catch (IOException e) {
            Log.w(TAG, "cannot install " + prefix, e);
            return 0;
        }
    }

    // An APK built without the iOS SDK has no bundled files to update.
    static boolean differs(Context c, String prefix, File installed) throws IOException {
        try (ZipFile apk = new ZipFile(c.getApplicationInfo().sourceDir)) {
            for (Enumeration<? extends ZipEntry> all = apk.entries(); all.hasMoreElements(); ) {
                ZipEntry e = all.nextElement();
                if (e.isDirectory() || !e.getName().startsWith(prefix)) continue;
                File file = new File(installed, e.getName().substring(prefix.length()));
                if (!file.isFile() || file.length() != e.getSize()) return true;
                try (InputStream in = apk.getInputStream(e)) {
                    if (!Arrays.equals(readAll(in), readAll(file))) return true;
                }
            }
        }
        return false;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) all.write(buf, 0, n);
        return all.toByteArray();
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }
}
