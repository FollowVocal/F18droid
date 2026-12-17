// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Host JVM tests for the real launch-control flow (BootGuard, used by Kernel.boot). Runs real
 * host fwprep processes against real 359-D metadata copies (pass the metadata dir as args[1])
 * or a synthetic root, and fake processes for timeout/unconfirmed-exit cases. Every failure
 * case asserts that the launch callback (the ikernel start entry) was never invoked.
 *
 *   javac --release 8 -d build/host/java-classes \
 *       app/src/dev/idroid/panel/BootGuard.java tests/host/BootGuardTest.java
 *   java -cp build/host/java-classes dev.idroid.panel.BootGuardTest \
 *       /path/to/host/fwprep /path/to/round51/backups/critical
 */
public final class BootGuardTest {
    private static int checks;
    private static int failures;
    private static File fwprep;
    private static File metadata; // round51/backups/critical-like: core/SystemVersion.plist, registry/*

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.err.println("FAIL: " + what);
        }
    }

    private static void section(String name) { System.out.println("== " + name + " =="); }

    private static final class Ctx {
        final File home, root;
        Ctx(File home, File root) { this.home = home; this.root = root; }
    }

    private static Ctx fresh(boolean withFixture, boolean ios18) throws IOException {
        File home = Files.createTempDirectory("bootguard-test-").toFile();
        File root = new File(home, "root");
        File core = new File(root, "System/Library/CoreServices");
        File cache = new File(root, "System/Library/Caches/idroid");
        check(core.mkdirs() && cache.mkdirs(), "create root directories");
        if (withFixture && metadata != null && ios18) {
            copy(new File(metadata, "core/SystemVersion.plist"), new File(core, "SystemVersion.plist"));
            File reg = new File(metadata, "registry");
            for (File f : reg.listFiles()) copy(f, new File(cache, f.getName()));
        } else {
            writeSystemVersion(core, ios18 ? "18.6.2" : "27.2.1", ios18 ? "22G100" : "24B156");
            write(new File(cache, "DeviceTree"), treeWithModel("iPhone14,7"));
        }
        return new Ctx(home, root);
    }

    private static final class Log implements BootGuard.Logger {
        final List<String> warnings = new ArrayList<>();
        @Override public void warn(String m) { warnings.add(m); }
        boolean has(String part) {
            for (String w : warnings) if (w.contains(part)) return true;
            return false;
        }
    }

    private static final class PlanBuilder {
        final Ctx c;
        final String profile;
        final Log log = new Log();
        final AtomicInteger launches = new AtomicInteger();
        final AtomicInteger prepared = new AtomicInteger();
        final AtomicInteger camera = new AtomicInteger();
        BootGuard.Plan plan = new BootGuard.Plan();

        PlanBuilder(Ctx c, String profile) {
            this.c = c;
            this.profile = profile;
            plan.fwprep = fwprep;
            plan.registryCommand = Arrays.asList(fwprep.getPath(), "registry", "-root", c.root.getPath(), "-device", profile);
            plan.verifyCommand = Arrays.asList(fwprep.getPath(), "verify", "-root", c.root.getPath(), "-device", profile);
            plan.registryLog = new File(c.home, "fwprep-registry.log");
            plan.verifyLog = new File(c.home, "fwprep-verify.log");
            plan.registryLogLabel = "files/ios18/fwprep-registry.log";
            plan.verifyLogLabel = "files/ios18/fwprep-verify.log";
            plan.timeoutMs = 10_000;
            plan.terminateGraceMs = 250;
            plan.alreadyRunning = () -> false;
            plan.prepareRoot = prepared::incrementAndGet;
            plan.cameraPrep = camera::incrementAndGet;
            plan.launch = launches::incrementAndGet;
            plan.logger = log;
        }
    }

    private static boolean readIdentity(Ctx c, String key, String want) throws IOException {
        File f = new File(c.root, "System/Library/Caches/idroid/identity");
        if (!f.isFile()) return false;
        for (String line : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) {
            if (line.startsWith(key + "=")) return line.equals(key + "=" + want);
        }
        return false;
    }

    private static String stamp(Ctx c) throws IOException {
        File f = new File(c.root, "System/Library/Caches/idroid/registry.version");
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim() : "<missing>";
    }

    private static boolean registryContains(Ctx c, String needle) throws IOException {
        File f = new File(c.root, "System/Library/Caches/idroid/registry.bin");
        if (!f.isFile()) return false;
        byte[] b = Files.readAllBytes(f.toPath());
        return new String(b, StandardCharsets.ISO_8859_1).contains(needle);
    }

    private static String logText(File f) throws IOException {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    // 1. Normal refresh: fwprep registry migrates/refreshes, verify runs before and after
    // camera preparation, and the launcher is called exactly once.
    private static void testNormalRefreshAndLaunch() throws Exception {
        section("1. normal refresh -> verified -> launch");
        Ctx c = fresh(true, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        b.camera.set(0);
        b.plan.cameraPrep = () -> b.camera.incrementAndGet();
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.STARTED, "normal: STARTED (" + r.detail + ")");
        check(b.launches.get() == 1, "normal: ikernel launcher called once");
        check(b.camera.get() == 1, "normal: camera preparation ran");
        check(stamp(c).equals("8"), "normal: registry.version=8, got " + stamp(c));
        check(readIdentity(c, "os_version", "18.6.2"), "normal: identity os_version=18.6.2");
        check(readIdentity(c, "os_build", "22G100"), "normal: identity os_build=22G100");
        check(readIdentity(c, "os_release", "24.6.0"), "normal: identity os_release=24.6.0");
        check(readIdentity(c, "kern_version", "Darwin Kernel Version 24.6.0: Tue Jul 15 21:54:59 PDT 2025; root:xnu-11417.140.69~16/RELEASE_ARM64_T8110"),
                "normal: identity exact kern_version");
        check(registryContains(c, "Darwin Kernel Version 24.6.0"), "normal: registry IOKitBuildVersion 24.6.0");
        check(logText(b.plan.verifyLog).contains("verify: ok"), "normal: verify log has verify: ok");
        check(logText(b.plan.registryLog).contains("registry: made again"), "normal: registry log shows refresh");
    }

    // 2. Non-zero exit: no ikernel launch.
    private static void testNonzeroExitBlocksLaunch() throws Exception {
        section("2. non-zero exit blocks ikernel launch");
        Ctx c = fresh(false, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        b.plan.registryCommand = Arrays.asList("/bin/sh", "-c", "echo simulated-registry-error; exit 7");
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.FAILED, "nonzero: FAILED");
        check(b.launches.get() == 0, "nonzero: ikernel launcher NOT called");
        check(r.detail.contains("status 7"), "nonzero: detail has exit status (" + r.detail + ")");
        check(r.detail.contains("simulated-registry-error"), "nonzero: detail includes log tail");
        check(r.detail.contains("files/ios18/fwprep-registry.log"), "nonzero: detail has fixed diagnostic log path");
        check(b.log.has("registry refresh failed"), "nonzero: warning logged");
    }

    // 3. Missing fwprep binary: never starts any process or ikernel.
    private static void testMissingBinaryBlocks() throws Exception {
        section("3. missing fwprep binary blocks ikernel launch");
        Ctx c = fresh(false, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        final int[] starts = {0};
        b.plan.fwprep = new File(c.home, "no-such-libfwprep.so");
        b.plan.starter = (command, log) -> { starts[0]++; throw new IOException("must not start"); };
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.FAILED, "missing: FAILED");
        check(b.launches.get() == 0, "missing: ikernel launcher NOT called");
        check(starts[0] == 0, "missing: no process was started");
        check(r.detail.contains("fwprep binary missing"), "missing: explicit missing-binary detail (" + r.detail + ")");
    }

    // 4. Timeout: logs, terminates the child, confirms exit, does not launch; an unconfirmed
    // child refuses any retry until it is gone.
    private static final class RecordStarter implements BootGuard.ProcessStarter {
        Process process;
        final AtomicInteger starts = new AtomicInteger();
        @Override public Process start(List<String> command, File log) throws IOException {
            starts.incrementAndGet();
            process = BootGuard.startProcess(command, log);
            return process;
        }
    }

    private static void testTimeoutAndTermination() throws Exception {
        section("4. timeout logs, terminates child, confirms exit, blocks launch");
        Ctx c = fresh(false, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        b.plan.registryCommand = Arrays.asList("/bin/sh", "-c", "echo start; exec sleep 30");
        b.plan.timeoutMs = 300;
        b.plan.terminateGraceMs = 250;
        RecordStarter st = new RecordStarter();
        b.plan.starter = st;
        long t0 = System.nanoTime();
        BootGuard.Result r = BootGuard.run(b.plan);
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        check(r.outcome == BootGuard.Outcome.FAILED, "timeout: FAILED");
        check(b.launches.get() == 0, "timeout: ikernel launcher NOT called");
        check(st.process != null && !st.process.isAlive(), "timeout: child process terminated and confirmed exited");
        check(ms < 4000, "timeout: bounded runtime, got " + ms + " ms");
        check(r.detail.contains("timed out after 300 ms"), "timeout: detail says timed out (" + r.detail + ")");
        check(r.detail.contains("child terminated") || r.detail.contains("child force-killed"), "timeout: detail confirms termination");
        check(r.detail.contains("files/ios18/fwprep-registry.log"), "timeout: detail has log path");
        check(b.log.has("timed out after 300 ms"), "timeout: timeout warning logged");
    }

    private static final class HangingProcess extends Process {
        volatile boolean alive = true;
        boolean destroyed, forcibly;
        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public int waitFor() throws InterruptedException { while (alive) Thread.sleep(10); return 0; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            Thread.sleep(Math.min(20, Math.max(1, unit.toMillis(timeout))));
            return !alive;
        }
        @Override public int exitValue() { if (alive) throw new IllegalThreadStateException(); return 0; }
        @Override public void destroy() { destroyed = true; }
        @Override public Process destroyForcibly() { forcibly = true; return this; }
        @Override public boolean isAlive() { return alive; }
    }

    private static void testUnconfirmedExitRefusesRetry() throws Exception {
        section("4b. unconfirmed child exit refuses concurrent/retry launch");
        Ctx c = fresh(false, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        HangingProcess hang = new HangingProcess();
        final AtomicInteger starts = new AtomicInteger();
        b.plan.starter = (command, log) -> { starts.incrementAndGet(); return hang; };
        b.plan.timeoutMs = 100;
        b.plan.terminateGraceMs = 100;
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.FAILED, "unconfirmed: FAILED");
        check(b.launches.get() == 0, "unconfirmed: ikernel launcher NOT called");
        check(hang.destroyed && hang.forcibly, "unconfirmed: destroy and destroyForcibly attempted");
        check(r.detail.contains("could not confirm child exit"), "unconfirmed: detail (" + r.detail + ")");
        // A retry while the old child may still be alive must not start another fwprep or launch.
        PlanBuilder retry = new PlanBuilder(c, "iPhone14,7-ios18");
        retry.plan.starter = (command, log) -> { starts.incrementAndGet(); return new HangingProcess(); };
        BootGuard.Result r2 = BootGuard.run(retry.plan);
        check(r2.outcome == BootGuard.Outcome.FAILED, "unconfirmed retry: FAILED");
        check(retry.launches.get() == 0, "unconfirmed retry: ikernel launcher NOT called");
        check(starts.get() == 1, "unconfirmed retry: no second fwprep process started, starts=" + starts.get());
        check(r2.detail.contains("still running"), "unconfirmed retry: detail (" + r2.detail + ")");
        // Once the old child is gone, a normal attempt can proceed.
        hang.alive = false;
        PlanBuilder after = new PlanBuilder(c, "iPhone14,7-ios18");
        BootGuard.Result r3 = BootGuard.run(after.plan);
        check(r3.outcome == BootGuard.Outcome.STARTED, "after child exit: STARTED (" + r3.detail + ")");
        check(after.launches.get() == 1, "after child exit: launcher called once");
    }

    // 5. Interrupt and IO exception block launch; interrupt status is preserved; retry works.
    private static void testInterruptAndRetry() throws Exception {
        section("5. interrupt blocks launch, preserves interrupt status, retry works");
        Ctx c = fresh(false, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        b.plan.registryCommand = Arrays.asList("/bin/sh", "-c", "echo start; exec sleep 30");
        b.plan.timeoutMs = 10_000;
        b.plan.terminateGraceMs = 250;
        final CountDownLatch started = new CountDownLatch(1);
        final RecordStarter st = new RecordStarter();
        b.plan.starter = (command, log) -> {
            Process p = st.start(command, log);
            started.countDown();
            return p;
        };
        final BootGuard.Result[] result = new BootGuard.Result[1];
        final AtomicBoolean interruptPreserved = new AtomicBoolean();
        Thread t = new Thread(() -> {
            result[0] = BootGuard.run(b.plan);
            interruptPreserved.set(Thread.currentThread().isInterrupted());
        }, "bootguard-interrupt-test");
        t.start();
        check(started.await(3, TimeUnit.SECONDS), "interrupt: child started");
        Thread.sleep(100);
        t.interrupt();
        t.join(5000);
        check(!t.isAlive(), "interrupt: thread returned");
        check(result[0] != null && result[0].outcome == BootGuard.Outcome.FAILED, "interrupt: FAILED");
        check(result[0] != null && result[0].detail.contains("interrupted"), "interrupt: detail (" + (result[0] == null ? "null" : result[0].detail) + ")");
        check(b.launches.get() == 0, "interrupt: ikernel launcher NOT called");
        check(st.process != null && !st.process.isAlive(), "interrupt: child terminated and confirmed exited");
        check(interruptPreserved.get(), "interrupt: thread interrupt status preserved");
        // Retry normally works.
        PlanBuilder retry = new PlanBuilder(c, "iPhone14,7-ios18");
        BootGuard.Result r2 = BootGuard.run(retry.plan);
        check(r2.outcome == BootGuard.Outcome.STARTED, "interrupt retry: STARTED (" + r2.detail + ")");
        check(retry.launches.get() == 1, "interrupt retry: launcher called once");

        // Interrupted before start: no process is started and the launcher is not called.
        PlanBuilder pre = new PlanBuilder(fresh(false, true), "iPhone14,7-ios18");
        final int[] starts = {0};
        pre.plan.starter = (command, log) -> { starts[0]++; throw new IOException("must not start"); };
        Thread.currentThread().interrupt();
        BootGuard.Result r3 = BootGuard.run(pre.plan);
        Thread.interrupted(); // clear for the rest of the test
        check(r3.outcome == BootGuard.Outcome.FAILED, "pre-interrupt: FAILED");
        check(starts[0] == 0, "pre-interrupt: no process started");
        check(pre.launches.get() == 0, "pre-interrupt: ikernel launcher NOT called");
        check(r3.detail.contains("interrupted before"), "pre-interrupt: detail (" + r3.detail + ")");
    }

    private static void testIoExceptionBlocksAndRetry() throws Exception {
        section("5b. IO exception starting fwprep blocks launch; retry works");
        Ctx c = fresh(false, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        b.plan.starter = (command, log) -> { throw new IOException("simulated EACCES: cannot execute"); };
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.FAILED, "io: FAILED");
        check(b.launches.get() == 0, "io: ikernel launcher NOT called");
        check(r.detail.contains("cannot execute"), "io: detail (" + r.detail + ")");
        check(b.log.has("cannot execute"), "io: warning logged");
        PlanBuilder retry = new PlanBuilder(c, "iPhone14,7-ios18");
        BootGuard.Result r2 = BootGuard.run(retry.plan);
        check(r2.outcome == BootGuard.Outcome.STARTED, "io retry: STARTED (" + r2.detail + ")");
        check(retry.launches.get() == 1, "io retry: launcher called once");
    }

    // 6. Inconsistent version files block launch: fwprep verify fails structurally, and a
    // camera step that breaks metadata is caught by the post-camera verify.
    private static Ctx prepareV8() throws Exception {
        Ctx c = fresh(true, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.STARTED, "bootstrap v8: STARTED (" + r.detail + ")");
        return c;
    }

    private static void testVersionInconsistencyBlocks() throws Exception {
        section("6. version file inconsistency blocks launch");
        Ctx c = prepareV8();
        // Tamper identity; registry refresh command is a no-op (exit 0), so only the real
        // fwprep verify can catch it: the guard must not launch.
        File id = new File(c.root, "System/Library/Caches/idroid/identity");
        String good = new String(Files.readAllBytes(id.toPath()), StandardCharsets.UTF_8);
        Files.write(id.toPath(), good.replace("os_version=18.6.2", "os_version=18.6.3").getBytes(StandardCharsets.UTF_8));
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        b.plan.registryCommand = Arrays.asList("/bin/sh", "-c", "exit 0");
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.FAILED, "mismatch: FAILED");
        check(b.launches.get() == 0, "mismatch: ikernel launcher NOT called");
        check(r.detail.contains("version check failed after registry refresh"), "mismatch: detail stage (" + r.detail + ")");
        check(r.detail.contains("identity os_version"), "mismatch: explicit identity error (" + r.detail + ")");
        check(r.detail.contains("files/ios18/fwprep-verify.log"), "mismatch: verify log path");
        check(logText(b.plan.verifyLog).contains("identity os_version"), "mismatch: verify log has error");

        // Wrong stamp: verify catches registry.version without a refresh repairing it.
        Ctx c2 = prepareV8();
        Files.write(new File(c2.root, "System/Library/Caches/idroid/registry.version").toPath(), "7\n".getBytes(StandardCharsets.UTF_8));
        PlanBuilder b2 = new PlanBuilder(c2, "iPhone14,7-ios18");
        b2.plan.registryCommand = Arrays.asList("/bin/sh", "-c", "exit 0");
        BootGuard.Result r2 = BootGuard.run(b2.plan);
        check(r2.outcome == BootGuard.Outcome.FAILED, "stamp: FAILED");
        check(b2.launches.get() == 0, "stamp: ikernel launcher NOT called");
        check(r2.detail.contains("registry.version"), "stamp: explicit stamp error (" + r2.detail + ")");
    }

    private static void testCameraConsistency() throws Exception {
        section("6b. camera preparation: benign continues, metadata corruption blocks");
        // Benign camera preparation: post-camera verify passes and launch happens.
        Ctx c = prepareV8();
        PlanBuilder benign = new PlanBuilder(c, "iPhone14,7-ios18");
        benign.camera.set(0);
        benign.plan.cameraPrep = () -> {
            benign.camera.incrementAndGet();
            Files.write(new File(c.home, "camera-marker").toPath(), "ok".getBytes(StandardCharsets.UTF_8));
        };
        BootGuard.Result rb = BootGuard.run(benign.plan);
        check(rb.outcome == BootGuard.Outcome.STARTED, "camera benign: STARTED (" + rb.detail + ")");
        check(benign.launches.get() == 1, "camera benign: launcher called once");
        check(benign.camera.get() == 1, "camera benign: camera ran");

        // Camera failure that leaves metadata intact does not block launch.
        Ctx c2 = prepareV8();
        PlanBuilder camErr = new PlanBuilder(c2, "iPhone14,7-ios18");
        camErr.plan.cameraPrep = () -> { throw new IOException("simulated camera provider failure"); };
        BootGuard.Result re = BootGuard.run(camErr.plan);
        check(re.outcome == BootGuard.Outcome.STARTED, "camera error (metadata ok): STARTED (" + re.detail + ")");
        check(camErr.launches.get() == 1, "camera error (metadata ok): launcher called once");
        check(camErr.log.has("camera preparation failed"), "camera error: warning logged");

        // Camera step corrupts metadata: post-camera verify must block launch.
        Ctx c3 = prepareV8();
        PlanBuilder bad = new PlanBuilder(c3, "iPhone14,7-ios18");
        bad.plan.cameraPrep = () -> {
            File id = new File(c3.root, "System/Library/Caches/idroid/identity");
            String s = new String(Files.readAllBytes(id.toPath()), StandardCharsets.UTF_8);
            Files.write(id.toPath(), s.replace("os_release=24.6.0", "os_release=27.2.0").getBytes(StandardCharsets.UTF_8));
        };
        BootGuard.Result r3 = BootGuard.run(bad.plan);
        check(r3.outcome == BootGuard.Outcome.FAILED, "camera corruption: FAILED");
        check(bad.launches.get() == 0, "camera corruption: ikernel launcher NOT called");
        check(r3.detail.contains("version check failed after camera preparation"), "camera corruption: stage (" + r3.detail + ")");
        check(r3.detail.contains("identity os_release"), "camera corruption: explicit identity error (" + r3.detail + ")");
    }

    // 7. Partial/blocked write failure: fwprep fails and restores the previous metadata; no
    // ikernel launch; retry after removing the obstruction succeeds.
    private static void testPartialWriteFailureAndRetry() throws Exception {
        section("7. partial/blocked write failure restores old metadata, no launch, retry succeeds");
        Ctx c = fresh(true, true);
        File idPath = new File(c.root, "System/Library/Caches/idroid/identity");
        File oldReg = new File(c.root, "System/Library/Caches/idroid/registry.bin");
        byte[] oldRegBytes = oldReg.isFile() ? Files.readAllBytes(oldReg.toPath()) : null;
        if (idPath.exists()) idPath.delete();
        check(idPath.mkdir(), "write-failure: create identity directory obstruction");
        String oldStamp = stamp(c);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.FAILED, "write-failure: FAILED");
        check(b.launches.get() == 0, "write-failure: ikernel launcher NOT called");
        check(r.detail.contains("registry refresh failed"), "write-failure: refresh failed detail (" + r.detail + ")");
        check(idPath.isDirectory(), "write-failure: obstruction remains; no partial identity");
        check(stamp(c).equals(oldStamp), "write-failure: old stamp preserved (" + oldStamp + " -> " + stamp(c) + ")");
        if (oldRegBytes != null) {
            check(Arrays.equals(oldRegBytes, Files.readAllBytes(oldReg.toPath())), "write-failure: old registry.bin byte-identical after failed commit");
        }
        // Retry after removing the obstruction.
        check(idPath.delete(), "write-failure: remove obstruction");
        PlanBuilder retry = new PlanBuilder(c, "iPhone14,7-ios18");
        BootGuard.Result r2 = BootGuard.run(retry.plan);
        check(r2.outcome == BootGuard.Outcome.STARTED, "write-failure retry: STARTED (" + r2.detail + ")");
        check(retry.launches.get() == 1, "write-failure retry: launcher called once");
        check(stamp(c).equals("8"), "write-failure retry: stamp=8");
        check(readIdentity(c, "os_version", "18.6.2"), "write-failure retry: identity written");
    }

    // 8. Existing running system: no refresh, no camera, no launch.
    private static void testAlreadyRunningSkipsLaunch() throws Exception {
        section("8. existing running system does not start another");
        Ctx c = fresh(false, true);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7-ios18");
        b.plan.alreadyRunning = () -> true;
        final int[] starts = {0};
        b.plan.starter = (command, log) -> { starts[0]++; throw new IOException("must not start"); };
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.ALREADY_RUNNING, "running: ALREADY_RUNNING");
        check(b.launches.get() == 0 && b.prepared.get() == 0 && b.camera.get() == 0 && starts[0] == 0,
                "running: no preparation, camera, process or launcher");
        check(r.detail.contains("already running"), "running: detail (" + r.detail + ")");
    }

    // Removed iOS27 profile: the guard must refuse it and never launch ikernel.
    private static void testDefaultProfileStillStarts() throws Exception {
        section("9. legacy iOS27 profile (iPhone14,7 / 27.2.1) is refused");
        Ctx c = fresh(false, false);
        PlanBuilder b = new PlanBuilder(c, "iPhone14,7");
        BootGuard.Result r = BootGuard.run(b.plan);
        check(r.outcome == BootGuard.Outcome.FAILED, "legacy profile: FAILED (" + r.detail + ")");
        check(b.launches.get() == 0, "legacy profile: ikernel launcher NOT called");
        check(r.detail.contains("version check failed") || r.detail.contains("unknown device profile"), "legacy profile: explicit failure detail (" + r.detail + ")");
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: BootGuardTest HOST_FWPREP [METADATA_DIR]");
            System.exit(2);
        }
        fwprep = new File(args[0]).getAbsoluteFile();
        if (!fwprep.isFile()) {
            System.err.println("BootGuardTest: host fwprep not found: " + fwprep);
            System.exit(2);
        }
        if (args.length >= 2) {
            metadata = new File(args[1]).getAbsoluteFile();
            if (!new File(metadata, "registry/DeviceTree").isFile() && !new File(metadata, "registry/registry.bin").isFile()) {
                System.err.println("BootGuardTest: metadata dir lacks registry/DeviceTree: " + metadata);
                System.exit(2);
            }
        }
        testNormalRefreshAndLaunch();
        testNonzeroExitBlocksLaunch();
        testMissingBinaryBlocks();
        testTimeoutAndTermination();
        testUnconfirmedExitRefusesRetry();
        testInterruptAndRetry();
        testIoExceptionBlocksAndRetry();
        testVersionInconsistencyBlocks();
        testCameraConsistency();
        testPartialWriteFailureAndRetry();
        testAlreadyRunningSkipsLaunch();
        testDefaultProfileStillStarts();
        if (failures > 0) {
            System.err.println("BootGuardTest: " + failures + " failure(s), " + checks + " checks");
            System.exit(1);
        }
        System.out.println("BootGuardTest: all " + checks + " checks passed");
    }

    // ---- helpers ----

    private static void write(File f, byte[] data) throws IOException {
        File p = f.getParentFile();
        if (p != null && !p.isDirectory()) p.mkdirs();
        Files.write(f.toPath(), data);
    }

    private static void copy(File from, File to) throws IOException {
        write(to, Files.readAllBytes(from.toPath()));
    }

    private static void writeSystemVersion(File core, String version, String build) throws IOException {
        String plist = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "\t<key>ProductBuildVersion</key>\n\t<string>" + build + "</string>\n"
                + "\t<key>ProductVersion</key>\n\t<string>" + version + "</string>\n"
                + "</dict>\n</plist>\n";
        write(new File(core, "SystemVersion.plist"), plist.getBytes(StandardCharsets.UTF_8));
    }

    private static void putU32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >>> 8) & 0xff);
        out.write((v >>> 16) & 0xff);
        out.write((v >>> 24) & 0xff);
    }

    private static byte[] treeWithModel(String model) throws IOException {
        String[][] props = {
                {"name", "device-tree"}, {"model", model}, {"compatible", "D27AP\0" + model + "\0AppleARM"}, {"target-type", "D27"},
        };
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        putU32(b, props.length);
        putU32(b, 0);
        for (String[] p : props) {
            byte[] name = new byte[32];
            byte[] nb = p[0].getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(nb, 0, name, 0, Math.min(nb.length, 32));
            b.write(name);
            byte[] val = (p[1] + "\0").getBytes(StandardCharsets.ISO_8859_1);
            putU32(b, val.length);
            b.write(val);
            while (b.size() % 4 != 0) b.write(0);
        }
        return b.toByteArray();
    }
}
