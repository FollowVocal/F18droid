// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** HOST MOCK: R118-C-FIX-03 Kernel switch gate semantics (DeviceSwitchFlow used by Kernel.switchTo). */
public final class KernelSwitchResultTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static void resetCurrent() throws Exception {
        Field f = Device.class.getDeclaredField("current");
        f.setAccessible(true);
        f.set(null, null);
    }

    private static class Backend implements DeviceSwitchFlow.Backend {
        final Context c;
        final int port;
        final boolean stopClosesPanel;
        int stops, selects;
        boolean oldStopped;
        Backend(Context c, int port, boolean stopClosesPanel) {
            this.c = c; this.port = port; this.stopClosesPanel = stopClosesPanel;
        }
        @Override public PanelProbeResult probe(int p, java.util.function.BooleanSupplier cancel) {
            return PanelProbe.probe(p, PanelProbe.POWER, cancel);
        }
        @Override public void stopOldGuest() { stops++; oldStopped = true; }
        @Override public boolean panelStillServing() {
            if (oldStopped && stopClosesPanel) return false;
            return PanelProbe.probe(port) == PanelProbeResult.RESPONDED;
        }
        @Override public long uptimeMillis() { return System.currentTimeMillis(); }
        @Override public void sleep(long millis) {
            try { Thread.sleep(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        @Override public void select(Device target) { selects++; Device.select(c, target); }
        @Override public boolean currentIs(Device target) { return Device.current(c) == target; }
    }

    private static File newDir() throws IOException {
        return Files.createTempDirectory("r118c-fix03-kernel").toFile();
    }

    private static String saved(File dir) throws IOException {
        File f = new File(dir, "device");
        return f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "<absent>";
    }

    private static void assertFailedUntouched(File dir, Context c, Backend b, int expectedStops) throws Exception {
        check(b.selects == 0, "Device.select must not be called on failed probe: " + b.selects);
        check(b.stops == expectedStops, "old guest stop calls: " + b.stops);
        check(Device.current(c) == Device.IOS18, "Device.current must remain D27: " + Device.current(c));
        check("<absent>".equals(saved(dir)), "files/device must remain absent: " + saved(dir));
        check(!new File(dir, "ios18-iphone16pro").exists(), "D93 guest directory must not be created");
    }

    public static void main(String[] args) throws Exception {
        testNormalResponse();
        testSilentTimeout();
        testPeerDisconnected();
        testPartialEof();
        testBadMagic();
        testConnectionRefused();
        testCancelled();
        testD27Default();
        testMainThreadGuardSource();
        System.out.println("KernelSwitchResultTest: PASS");
    }

    private static void testNormalResponse() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        check(Device.current(c) == Device.IOS18, "fresh profile starts D27");
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.RESPOND)) {
            Backend b = new Backend(c, s.port(), true);
            boolean ok = DeviceSwitchFlow.run(s.port(), Device.IPHONE16PRO, () -> false, 5000, b);
            check(ok, "normal switch succeeds");
            check(b.stops == 1 && b.selects == 1, "stop + select once");
            check(Device.current(c) == Device.IPHONE16PRO, "current is D93");
            check("iPhone17,1-ios18".equals(saved(dir)), "D93 saved: " + saved(dir));
            check(!new File(dir, "ios18-iphone16pro/root").exists(), "no D93 guest root created");
        }
    }

    private static void testSilentTimeout() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        check(Device.current(c) == Device.IOS18, "fresh profile starts D27");
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.SILENT)) {
            Backend b = new Backend(c, s.port(), true);
            boolean threw = false;
            try {
                DeviceSwitchFlow.run(s.port(), Device.IPHONE16PRO, () -> false, 5000, b);
            } catch (PanelProbeException e) {
                threw = e.result == PanelProbeResult.TIMEOUT;
            }
            check(threw, "silent panel throws PanelProbeException(TIMEOUT)");
            assertFailedUntouched(dir, c, b, 0);
        }
        // Through DeviceSwitchCoordinator exactly as SettingsActivity does: failure path with typed TOAST key.
        File dir2 = newDir();
        resetCurrent();
        Context c2 = new Context(dir2);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.SILENT)) {
            Backend b = new Backend(c2, s.port(), true);
            DeviceSwitchCoordinator<Device> coord = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                    (target, cancel) -> DeviceSwitchFlow.run(s.port(), target, cancel::isCancelled, 5000, b));
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<DeviceSwitchCoordinator.Outcome<Device>> outcome = new AtomicReference<>();
            check(coord.submit(Device.IPHONE16PRO, o -> { outcome.set(o); done.countDown(); }), "submitted");
            check(done.await(5, TimeUnit.SECONDS), "timeout outcome delivered");
            check(outcome.get() != null && !outcome.get().ok && !outcome.get().cancelled,
                    "TIMEOUT outcome is failure, not cancelled:");
            check(outcome.get().probeResult == PanelProbeResult.TIMEOUT,
                    "typed outcome carries TIMEOUT for UI message: " + outcome.get().probeResult);
            assertFailedUntouched(dir2, c2, b, 0);
        } finally {
            worker.shutdownNow();
        }
    }

    private static void testPeerDisconnected() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.CLOSE_CLEAN)) {
            Backend b = new Backend(c, s.port(), true);
            boolean ok = DeviceSwitchFlow.run(s.port(), Device.IPHONE16PRO, () -> false, 5000, b);
            check(ok, "clean peer disconnect allows switch");
            check(b.stops == 1 && b.selects == 1, "stop + select once");
            check(Device.current(c) == Device.IPHONE16PRO, "current D93");
            check("iPhone17,1-ios18".equals(saved(dir)), "D93 persisted");
        }
    }

    private static void testPartialEof() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        check(Device.current(c) == Device.IOS18, "fresh D27");
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.PARTIAL)) {
            Backend b = new Backend(c, s.port(), true);
            boolean threw = false;
            try { DeviceSwitchFlow.run(s.port(), Device.IPHONE16PRO, () -> false, 5000, b); }
            catch (PanelProbeException e) { threw = e.result == PanelProbeResult.PROTOCOL_ERROR; }
            check(threw, "partial response then EOF must be PROTOCOL_ERROR");
            assertFailedUntouched(dir, c, b, 0);
        }
    }

    private static void testBadMagic() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        check(Device.current(c) == Device.IOS18, "fresh D27");
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.BAD_MAGIC)) {
            Backend b = new Backend(c, s.port(), true);
            boolean threw = false;
            try { DeviceSwitchFlow.run(s.port(), Device.IPHONE16PRO, () -> false, 5000, b); }
            catch (PanelProbeException e) { threw = e.result == PanelProbeResult.PROTOCOL_ERROR; }
            check(threw, "bad magic must be PROTOCOL_ERROR");
            assertFailedUntouched(dir, c, b, 0);
        }
    }

    private static void testConnectionRefused() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        check(Device.current(c) == Device.IOS18, "fresh D27");
        int port;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        Backend b = new Backend(c, port, true);
        boolean threw = false;
        try { DeviceSwitchFlow.run(port, Device.IPHONE16PRO, () -> false, 5000, b); }
        catch (PanelProbeException e) { threw = e.result == PanelProbeResult.CONNECTION_REFUSED; }
        check(threw, "connection refused must fail conservatively as CONNECTION_REFUSED, never silent success");
        assertFailedUntouched(dir, c, b, 0);
    }

    private static void testCancelled() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.RESPOND)) {
            Backend b = new Backend(c, s.port(), true);
            boolean ok = DeviceSwitchFlow.run(s.port(), Device.IPHONE16PRO, () -> true, 5000, b);
            check(!ok, "pre-cancelled switch does not complete");
            check(b.stops == 0 && b.selects == 0, "cancelled switch never stops/selects");
            check(Device.current(c) == Device.IOS18 && "<absent>".equals(saved(dir)),
                    "cancelled switch leaves selection untouched");
        }
        try (PanelTestServer s = new PanelTestServer(PanelTestServer.Mode.RESPOND)) {
            AtomicBoolean cancel = new AtomicBoolean();
            Backend b = new Backend(c, s.port(), false) {
                @Override public PanelProbeResult probe(int p, java.util.function.BooleanSupplier ignored) {
                    PanelProbeResult r = PanelProbe.probe(p);
                    cancel.set(true);  // cancellation lands while preflight probe is completing
                    return r;
                }
            };
            boolean ok = DeviceSwitchFlow.run(s.port(), Device.IPHONE16PRO, cancel::get, 5000, b);
            check(!ok, "cancel after probe before commit returns false");
            check(b.stops == 0 && b.selects == 0, "cancel before commit never stops/selects");
            check(Device.current(c) == Device.IOS18 && "<absent>".equals(saved(dir)),
                    "pre-commit cancel does not save target");
        }
    }

    private static void testD27Default() throws Exception {
        File dir = newDir();
        resetCurrent();
        Context c = new Context(dir);
        check(Device.listed()[0] == Device.IOS18, "D27 remains first listed/default");
        check("iPhone14,7-ios18".equals(Device.IOS18.model), "D27 model unchanged");
        check("iPhone14,7".equals(Device.IOS18.productType()), "D27 product type unchanged");
        check(Device.IOS18.home(c).equals(new File(dir, "ios18")), "D27 guest path ios18 unchanged");
        check(Device.current(c) == Device.IOS18, "missing files/device defaults to D27");
        Device.select(c, Device.IOS18);
        check(Device.current(c) == Device.IOS18 && "iPhone14,7-ios18".equals(saved(dir)),
                "D27 selection persists as before");
    }

    private static void testMainThreadGuardSource() throws Exception {
        // Host test cannot load Android's Looper; assert the real Kernel source still guards UI thread
        // and routes through the tested DeviceSwitchFlow. On-device RevalidationActivity T10 exercises it.
        String src = new String(Files.readAllBytes(
                new File("app/src/dev/idroid/panel/Kernel.java").toPath()), StandardCharsets.UTF_8);
        check(src.contains("android.os.Looper.myLooper() == android.os.Looper.getMainLooper()"),
                "Kernel.switchTo main-thread guard present");
        check(src.contains("Kernel.switchTo must run off the main thread"),
                "Kernel.switchTo main-thread exception present");
        check(src.contains("DeviceSwitchFlow.run(port, target, cancelled, PANEL_GONE_MS, backend)"),
                "Kernel.switchTo delegates to tested DeviceSwitchFlow");
        check(!src.contains("PanelProbe.answers"), "old boolean PanelProbe.answers removed");
    }
}