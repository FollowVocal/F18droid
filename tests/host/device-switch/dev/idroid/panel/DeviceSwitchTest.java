// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** HOST MOCK: R118-C-FIX async switch, bounded probe, cancellation, single-flight (FIX-03 semantics). */
public final class DeviceSwitchTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        testBackgroundSuccess();
        testSocketTimeoutBounded();
        testPanelNoResponseFailsWithoutPersist();
        testConnectionRefusedIsExplicitFailure();
        testRapidClicksSingleFlight();
        testCancelBeforeStart();
        testDestroyedActivityCommittedSwitchStillPersists();
        testFailureDoesNotReportSuccess();
        testCancelAfterCommitStillPersists();
        System.out.println("DeviceSwitchTest: PASS");
    }

    private static void testBackgroundSuccess() throws Exception {
        try (PanelTestServer server = new PanelTestServer(PanelTestServer.Mode.RESPOND)) {
            ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "device-switch-test"));
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
            AtomicReference<Thread> actionThread = new AtomicReference<>();
            Thread caller = Thread.currentThread();
            DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                    (target, cancel) -> {
                        actionThread.set(Thread.currentThread());
                        PanelProbeResult r = PanelProbe.probe(server.port());
                        if (r != PanelProbeResult.RESPONDED) throw new PanelProbeException(r);
                        return "D93".equals(target);
                    });
            check(c.submit("D93", o -> { result.set(o); done.countDown(); }), "submit accepted");
            check(done.await(5, TimeUnit.SECONDS), "callback arrived");
            check(result.get().ok && !result.get().cancelled && result.get().target.equals("D93"),
                    "background switch succeeded");
            check(actionThread.get() != caller && "device-switch-test".equals(actionThread.get().getName()),
                    "socket probe ran on worker thread, not caller");
            worker.shutdownNow();
        }
    }

    private static void testSocketTimeoutBounded() throws Exception {
        try (PanelTestServer server = new PanelTestServer(PanelTestServer.Mode.SILENT)) {
            long start = System.nanoTime();
            PanelProbeResult r = PanelProbe.probe(server.port());
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(r == PanelProbeResult.TIMEOUT, "silent panel must return TIMEOUT");
            check(ms >= PanelProbe.READ_TIMEOUT_MS - 100 && ms < 2500, "bounded read timeout, took " + ms);
        }
    }

    private static void testPanelNoResponseFailsWithoutPersist() throws Exception {
        try (PanelTestServer server = new PanelTestServer(PanelTestServer.Mode.SILENT)) {
            ExecutorService worker = Executors.newSingleThreadExecutor();
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
            AtomicBoolean persisted = new AtomicBoolean();
            DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                    (target, cancel) -> {
                        PanelProbeResult r = PanelProbe.probe(server.port(), cancel::isCancelled);
                        if (r != PanelProbeResult.RESPONDED && r != PanelProbeResult.PEER_DISCONNECTED) {
                            throw new PanelProbeException(r);
                        }
                        persisted.set(true);
                        return true;
                    });
            c.submit("D93", o -> { result.set(o); done.countDown(); });
            check(done.await(5, TimeUnit.SECONDS), "no-response switch finishes");
            check(!result.get().ok && !result.get().cancelled, "silent panel is failure, not success");
            check(result.get().probeResult == PanelProbeResult.TIMEOUT, "outcome keeps TIMEOUT");
            check(!persisted.get(), "unresponsive panel must not persist target");
            worker.shutdownNow();
        }
    }

    private static void testConnectionRefusedIsExplicitFailure() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        check(PanelProbe.probe(port) == PanelProbeResult.CONNECTION_REFUSED, "closed port is CONNECTION_REFUSED");
        check(PanelProbe.probe(0) == PanelProbeResult.CONNECTION_REFUSED, "invalid port is CONNECTION_REFUSED");
        check(!PanelProbeResult.CONNECTION_REFUSED.allowsDeviceSwitch(), "refused is never a silent success");
    }

    private static void testRapidClicksSingleFlight() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> {
                    calls.incrementAndGet();
                    started.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return true;
                });
        check(c.submit("first", o -> { }), "first click accepted");
        check(!c.submit("second", o -> { }), "rapid second click rejected");
        check(started.await(5, TimeUnit.SECONDS), "first switch started");
        check(!c.submit("third", o -> { }), "third click rejected while in flight");
        release.countDown();
        check(c.submit("fourth", o -> { result.set(o); done.countDown(); }), "click after finish accepted");
        check(done.await(5, TimeUnit.SECONDS), "fourth completed");
        check(calls.get() == 2, "action ran twice total, not per rapid click: " + calls.get());
        check(result.get().ok && "fourth".equals(result.get().target), "later target succeeded");
        worker.shutdownNow();
    }

    private static void testCancelBeforeStart() throws Exception {
        Queue<Runnable> queued = new ArrayDeque<>();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(queued::add, Runnable::run,
                (target, cancel) -> { calls.incrementAndGet(); return true; });
        check(c.submit("D93", o -> { result.set(o); done.countDown(); }), "queued submit");
        c.cancel();
        queued.remove().run();
        check(done.await(5, TimeUnit.SECONDS), "cancelled outcome delivered");
        check(calls.get() == 0, "cancelled-before-start action never ran");
        check(result.get().cancelled && !result.get().ok, "cancelled outcome is not success");
        check(!c.isInFlight(), "single-flight released after cancellation");
    }

    private static void testDestroyedActivityCommittedSwitchStillPersists() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch callback = new CountDownLatch(1);
        AtomicBoolean persisted = new AtomicBoolean();
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> {
                    committed.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    persisted.set(true);
                    return true;
                });
        check(c.submit("D93", o -> { result.set(o); callback.countDown(); }), "submit before destroy");
        check(committed.await(5, TimeUnit.SECONDS), "switch committed");
        c.shutdown();
        release.countDown();
        check(callback.await(5, TimeUnit.SECONDS), "committed switch callback delivered");
        check(result.get().ok && persisted.get(), "committed switch still persisted after Activity destroy");
        check(!c.isInFlight(), "in-flight cleared");
        worker.shutdownNow();
    }

    private static void testFailureDoesNotReportSuccess() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> { throw new IOException("cannot keep the choice of device"); });
        c.submit("D93", o -> { result.set(o); done.countDown(); });
        check(done.await(5, TimeUnit.SECONDS), "failure delivered");
        check(!result.get().ok && !result.get().cancelled, "failure is not success");
        check(result.get().error.contains("cannot keep the choice"), "failure keeps diagnostic: " + result.get().error);
        worker.shutdownNow();
    }

    private static void testCancelAfterCommitStillPersists() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> {
                    if (cancel.isCancelled()) return false;
                    committed.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return true;
                });
        c.submit("D93", o -> { result.set(o); done.countDown(); });
        check(committed.await(5, TimeUnit.SECONDS), "committed");
        c.cancel();
        release.countDown();
        check(done.await(5, TimeUnit.SECONDS), "done");
        check(result.get().ok && !result.get().cancelled, "committed switch reports actual success");
        worker.shutdownNow();
    }
}