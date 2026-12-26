// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import java.io.File;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class KernelSwitchResultTest {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Backend implements DeviceSwitchFlow.Backend {
        final File files;
        final Context context;
        final Process child;
        final boolean terminate;
        final AtomicBoolean cancelOnStop;
        int stops, selects;
        PanelProbeResult probe;
        long clock;

        Backend(Process child, boolean terminate, AtomicBoolean cancelOnStop) throws Exception {
            files = Files.createTempDirectory("fix086-selection").toFile();
            context = new Context(files);
            this.child = child;
            this.terminate = terminate;
            this.cancelOnStop = cancelOnStop;
            resetCache();
        }

        static void resetCache() throws Exception {
            Field field = Device.class.getDeclaredField("current");
            field.setAccessible(true);
            field.set(null, null);
        }

        @Override public PanelProbeResult probe(int port, java.util.function.BooleanSupplier cancelled) {
            return probe = PanelProbe.probe(port, PanelProbe.POWER, cancelled);
        }

        @Override public void stopOldGuest() {
            stops++;
            if (cancelOnStop != null) cancelOnStop.set(true);
            if (child != null && terminate) child.destroyForcibly();
        }

        @Override public boolean oldGuestExited() { return child == null || !child.isAlive(); }
        @Override public long uptimeMillis() { return clock; }
        @Override public void sleep(long ms) {
            clock += ms;
            try {
                if (child != null && terminate) child.waitFor(ms, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        @Override public void select(Device target) {
            check(oldGuestExited(), "no selection while the old child is alive");
            selects++;
            Device.select(context, target);
        }

        @Override public boolean currentIs(Device target) { return Device.current(context) == target; }

        void checkSaved(Device target) throws Exception {
            check(target.model.equals(new String(Files.readAllBytes(new File(files, "device").toPath()),
                    StandardCharsets.UTF_8)), "file is committed");
            resetCache();
            check(Device.current(context) == target, "model survives a cache reload");
        }
    }

    public static void main(String[] args) throws Exception {
        int closedPort;
        try (ServerSocket port = new ServerSocket(0)) { closedPort = port.getLocalPort(); }
        Backend empty = new Backend(null, false, null);
        check(Device.current(empty.context) == Device.IOS18, "D27 remains default");
        check(DeviceSwitchFlow.run(closedPort, Device.IPHONE16PRO, null, 100, empty), "idle D27 to D93");
        check(empty.probe == PanelProbeResult.CONNECTION_REFUSED, "idle closed port");
        empty.checkSaved(Device.IPHONE16PRO);
        check(!new File(Device.IPHONE16PRO.home(empty.context), "root").exists(), "no synthetic D93 firmware created");
        check(DeviceSwitchFlow.run(closedPort, Device.IOS18, null, 100, empty), "idle D93 to D27");
        empty.checkSaved(Device.IOS18);

        for (PanelTestServer.Mode mode : new PanelTestServer.Mode[]{
                PanelTestServer.Mode.RESPOND, PanelTestServer.Mode.SILENT}) {
            Process old = new ProcessBuilder("sleep", "30").start();
            try (PanelTestServer panel = new PanelTestServer(mode)) {
                AtomicBoolean cancelled = new AtomicBoolean();
                Backend backend = new Backend(old, true, cancelled);
                Device.select(backend.context, Device.IPHONE16PRO);
                check(DeviceSwitchFlow.run(panel.port(), Device.IOS18, cancelled::get, 1000, backend),
                        "normal or hung guest switch completes after actual exit");
                check(backend.probe == (mode == PanelTestServer.Mode.SILENT
                        ? PanelProbeResult.TIMEOUT : PanelProbeResult.RESPONDED), "actual TCP result");
                check(cancelled.get() && backend.stops == 1 && backend.selects == 1,
                        "late cancellation preserves committed selection once exit is confirmed");
                backend.checkSaved(Device.IOS18);
            } finally {
                old.destroyForcibly().waitFor();
            }
        }

        Process stuck = new ProcessBuilder("sleep", "30").start();
        try (PanelTestServer panel = new PanelTestServer(PanelTestServer.Mode.SILENT)) {
            Backend backend = new Backend(stuck, false, null);
            Device.select(backend.context, Device.IPHONE16PRO);
            check(!DeviceSwitchFlow.run(panel.port(), Device.IOS18, null, 100, backend), "old child still alive");
            check(backend.probe == PanelProbeResult.TIMEOUT && stuck.isAlive(), "timeout did not prove exit");
            check(backend.stops == 1 && backend.selects == 0, "no commit on unconfirmed exit");
            backend.checkSaved(Device.IPHONE16PRO);
        } finally {
            stuck.destroyForcibly().waitFor();
        }

        Backend cancelled = new Backend(null, false, null);
        check(!DeviceSwitchFlow.run(closedPort, Device.IPHONE16PRO, () -> true, 100, cancelled), "pre-cancel");
        check(cancelled.stops == 0 && cancelled.selects == 0
                && !new File(cancelled.files, "device").exists(), "cancellation leaves selection alone");
        System.out.println("KernelSwitchResultTest: PASS (real TCP, child exit and persisted D27/D93)");
    }
}
