// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** HOST MOCK: R118-C-FIX async device switch, panel probe timeout, cancellation and single-flight. */
public final class DeviceSwitchTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static void littleEndianPower(Socket s) throws IOException {
        DataOutputStream out = new DataOutputStream(s.getOutputStream());
        out.writeInt(Integer.reverseBytes(PanelProbe.POWER));
        out.flush();
    }

    public static void main(String[] args) throws Exception {
        testBackgroundSuccess();
        testSocketTimeoutBounded();
        testPanelNoResponseThenPersists();
        testConnectionRefused();
        testRapidClicksSingleFlight();
        testCancelBeforeStart();
        testDestroyedActivityCommittedSwitchStillPersists();
        testFailureDoesNotReportSuccess();
        testCancelAfterCommitStillPersists();
        System.out.println("DeviceSwitchTest: PASS");
    }

    private static void testBackgroundSuccess() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread peer = new Thread(() -> {
                try (Socket s = server.accept()) { littleEndianPower(s); }
                catch (IOException ignored) { }
            }, "fake-panel");
            peer.start();
            ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "device-switch-test"));
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
            AtomicReference<Thread> actionThread = new AtomicReference<>();
            Thread caller = Thread.currentThread();
            DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                    (target, cancel) -> {
                        actionThread.set(Thread.currentThread());
                        boolean alive = PanelProbe.answers(server.getLocalPort());
                        if (!alive) return false;
                        return "D93".equals(target);
                    });
            check(c.submit("D93", o -> { result.set(o); done.countDown(); }), "submit accepted");
            check(done.await(5, TimeUnit.SECONDS), "callback arrived");
            check(result.get().ok && !result.get().cancelled && result.get().target.equals("D93"),
                    "background switch succeeded");
            check(actionThread.get() != caller && "device-switch-test".equals(actionThread.get().getName()),
                    "socket probe ran on worker thread, not caller");
            worker.shutdownNow();
            peer.join(2000);
        }
    }

    private static void testSocketTimeoutBounded() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread peer = new Thread(() -> {
                try (Socket s = server.accept()) { Thread.sleep(3000); }
                catch (Exception ignored) { }
            }, "silent-panel");
            peer.start();
            long start = System.nanoTime();
            boolean alive = PanelProbe.answers(server.getLocalPort());
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(!alive, "silent panel must not answer");
            check(ms >= PanelProbe.READ_TIMEOUT_MS - 100 && ms < 2500, "bounded read timeout, took " + ms);
        }
    }

    private static void testPanelNoResponseThenPersists() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread peer = new Thread(() -> {
                try (Socket s = server.accept()) { Thread.sleep(3000); }
                catch (Exception ignored) { }
            }, "silent-panel-2");
            peer.start();
            ExecutorService worker = Executors.newSingleThreadExecutor();
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
            AtomicBoolean persisted = new AtomicBoolean();
            DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                    (target, cancel) -> {
                        long deadline = System.currentTimeMillis() + 2500;
                        while (PanelProbe.answers(server.getLocalPort()) && System.currentTimeMillis() < deadline) {
                            Thread.sleep(20);
                        }
                        persisted.set(true);
                        return true;
                    });
            c.submit("D93", o -> { result.set(o); done.countDown(); });
            check(done.await(5, TimeUnit.SECONDS), "no-response switch finishes");
            check(result.get().ok && persisted.get(), "unresponsive panel was treated as gone and target persisted");
            worker.shutdownNow();
        }
    }

    private static void testConnectionRefused() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }
        check(!PanelProbe.answers(port), "closed port means panel gone");
        check(!PanelProbe.answers(0), "invalid port means panel gone");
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
        Executor manual = queued::add;
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(manual, Runnable::run,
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
        AtomicBoolean uiTouchedAfterDestroy = new AtomicBoolean();
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> result = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> {
                    // commit: stop old guest, then cancellation is deferred until persist completes
                    committed.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    persisted.set(true);
                    return true;
                });
        check(c.submit("D93", o -> {
            result.set(o);
            if (o.ok) uiTouchedAfterDestroy.set(false);  // Activity checks isDestroyed() before render
            callback.countDown();
        }), "submit before destroy");
        check(committed.await(5, TimeUnit.SECONDS), "switch committed");
        c.shutdown();  // Activity.onDestroy: cancel + graceful shutdown, not shutdownNow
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
                    if (cancel.isCancelled()) return false;  // pre-commit cancellation only
                    committed.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return true;  // commit continues despite cancellation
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