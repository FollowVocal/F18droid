package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Exercises the real LogShare.collect/share against minimal Android stubs (no device). */
public final class LogShareNamingTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static String read(ZipFile z, String name) throws Exception {
        try (InputStream in = z.getInputStream(z.getEntry(name))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void write(File f, String text) throws Exception {
        File p = f.getParentFile();
        if (p != null && !p.isDirectory() && !p.mkdirs()) throw new AssertionError("mkdir " + p);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("logshare-test").toFile();
        File logs = new File(tmp, "cache/logs");
        File home = new File(tmp, "home");
        check(logs.mkdirs(), "logs dir made");
        check(home.mkdirs(), "home made");
        write(new File(home, "ikernel.log"), "kernel line\n");
        write(new File(home, "gpu-host.log"), "gpu line\n");
        write(new File(home, "gpu-probe.log"), "probe\n");
        write(new File(home, "fwprep.log"), "fwprep\n");
        write(new File(home, "fwprep-job.log"), "fwprep-job\n");
        write(new File(home, "fwprep-registry.log"), "fwprep-registry\n");
        write(new File(home, "fwprep-verify.log"), "fwprep-verify\n");
        write(new File(home, "ikernel.args"), "arg=1\n");
        write(new File(home, "ikernel.run"), "run\n");
        write(new File(home, "gpu-host.args"), "host-arg=1\n");
        write(new File(home, "network-v4"), "192.0.2.1\n");
        File crash = new File(home, "root/private/var/mobile/Library/Logs/CrashReporter/old.ips");
        write(crash, "crash body\n");
        // A legacy cache file must still be cleaned just as before (archive shared once).
        write(new File(logs, "idroid-logs-20200101-000000.zip"), "old");

        LogProvider.DIR = logs;
        Kernel.HOME = home;
        File zip = LogShare.collect(new Context());

        check(zip.getParentFile().equals(logs), "archive stays in cache/logs");
        check(zip.getName().matches("F18droid-logs-\\d{8}-\\d{6}\\.zip"),
                "new archive name: " + zip.getName());
        check(!new File(logs, "idroid-logs-20200101-000000.zip").exists(),
                "old cache file cleaned as before");

        List<String> names = new ArrayList<>();
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> entries = z.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                names.add(entry.getName());
                check(entry.getName().startsWith("F18droid-logs/"), "rooted entry: " + entry.getName());
                check(entry.getMethod() == ZipEntry.DEFLATED, "compression unchanged: " + entry.getName());
            }
            for (String expected : new String[] {
                    "device.txt", "ikernel.log", "gpu-host.log", "gpu-probe.log", "fwprep.log",
                    "fwprep-job.log", "fwprep-registry.log", "fwprep-verify.log",
                    "ikernel.args", "ikernel.run", "gpu-host.args", "logcat.txt",
                    "crash/mobile/old.ips"}) {
                check(names.contains("F18droid-logs/" + expected), "entry " + expected);
            }
            String device = read(z, "F18droid-logs/device.txt");
            check(device.contains("Collected ") && device.contains("test-device"), "device.txt content format");
            check(read(z, "F18droid-logs/ikernel.log").equals("kernel line\n"), "log body unchanged");
            check(z.getEntry("idroid-logs/device.txt") == null, "no legacy root inside new zip");
        }

        Activity activity = new Activity();
        LogShare.share(activity, zip);
        Intent chooser = activity.started;
        check(chooser != null && "android.intent.action.CHOOSER".equals(chooser.action), "chooser shown");
        check("string-2".equals(chooser.text), "chooser title unchanged");
        Intent send = chooser.wrapped;
        check(send != null && "android.intent.action.SEND".equals(send.action), "send intent");
        check("application/zip".equals(send.type), "MIME unchanged");
        check(zip.getName().equals(send.subject), "subject is archive name");
        check(send.stream != null && send.stream.value.equals("content://logs/" + zip.getName()),
                "stream URI names the new archive");
        check((send.flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0, "read grant flag");
        check(zip.getName().equals(send.clipLabel) && send.clipUri == send.stream,
                "clip grant label follows archive name");
        check(chooser.excluded != null && chooser.excluded.length == 1
                && "dev.idroid.panel.InstallActivity".equals(chooser.excluded[0].name),
                "installer excluded from share chooser");

        System.out.println("LogShareNamingTest OK: " + checks + " checks");
    }
}