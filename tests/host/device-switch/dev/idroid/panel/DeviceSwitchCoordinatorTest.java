// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** HOST MOCK: R118-C-FIX-03 DeviceSwitchCoordinator typed outcomes, cancel, lifecycle, single-flight. */
public final class DeviceSwitchCoordinatorTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        testTypedProbeFailure();
        testGenericFailure();
        testSuccessAndSingleFlight();
        testCancelBeforeStart();
        testActivityDestroyedBeforeStart();
        testActivityDestroyedAfterCommitSingleCallback();
        System.out.println("DeviceSwitchCoordinatorTest: PASS");
    }

    private static void testTypedProbeFailure() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> out = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> { throw new PanelProbeException(PanelProbeResult.TIMEOUT); });
        c.submit("D93", o -> { out.set(o); done.countDown(); });
        check(done.await(5, TimeUnit.SECONDS), "outcome delivered");
        check(out.get() != null && !out.get().ok && !out.get().cancelled, "typed failure is not success");
        check(out.get().probeResult == PanelProbeResult.TIMEOUT, "typed probe result preserved");
        check(out.get().error.contains("TIMEOUT"), "diagnostic preserved: " + out.get().error);
        worker.shutdownNow();
    }

    private static void testGenericFailure() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> out = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> { throw new IOException("cannot keep the choice of device"); });
        c.submit("D93", o -> { out.set(o); done.countDown(); });
        check(done.await(5, TimeUnit.SECONDS), "failure delivered");
        check(!out.get().ok && !out.get().cancelled, "generic failure not success");
        check(out.get().probeResult == null, "generic failure has no panel probe result");
        check(out.get().error.contains("cannot keep the choice"), "generic diagnostic kept");
        worker.shutdownNow();
    }

    private static void testSuccessAndSingleFlight() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> out = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, Runnable::run,
                (target, cancel) -> {
                    calls.incrementAndGet();
                    started.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return true;
                });
        check(c.submit("first", o -> { }), "first accepted");
        check(!c.submit("second", o -> { }), "in-flight second rejected");
        check(started.await(5, TimeUnit.SECONDS), "started");
        check(!c.submit("third", o -> { }), "in-flight third rejected");
        release.countDown();
        check(c.submit("fourth", o -> { out.set(o); done.countDown(); }), "after finish accepted");
        check(done.await(5, TimeUnit.SECONDS), "fourth delivered");
        check(calls.get() == 2, "single-flight action calls: " + calls.get());
        check(out.get().ok && out.get().probeResult == null && "fourth".equals(out.get().target), "success outcome");
        worker.shutdownNow();
    }

    private static void testCancelBeforeStart() throws Exception {
        Queue<Runnable> queued = new ArrayDeque<>();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> out = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(queued::add, Runnable::run,
                (target, cancel) -> { calls.incrementAndGet(); return true; });
        check(c.submit("D93", o -> { out.set(o); done.countDown(); }), "queued");
        c.cancel();
        queued.remove().run();
        check(done.await(5, TimeUnit.SECONDS), "delivered");
        check(calls.get() == 0, "action never ran");
        check(out.get().cancelled && !out.get().ok && out.get().probeResult == null, "cancelled outcome");
        check(!c.isInFlight(), "in-flight released");
    }

    private static void testActivityDestroyedBeforeStart() throws Exception {
        Queue<Runnable> workers = new ArrayDeque<>();
        List<Runnable> callbacks = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(workers::add, callbacks::add,
                (target, cancel) -> { calls.incrementAndGet(); return true; });
        check(c.submit("D93", o -> { }), "queued before destroy");
        c.shutdown();  // SettingsActivity.onDestroy
        check(!c.submit("D93", o -> { }), "submit after shutdown rejected");
        workers.remove().run();
        check(calls.get() == 0, "cancelled action did not run");
        check(callbacks.size() == 1 && !c.isInFlight(), "exactly one callback queued, no duplicate");
        callbacks.remove(0).run();
        check(callbacks.isEmpty(), "callback delivered once");
    }

    private static void testActivityDestroyedAfterCommitSingleCallback() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        List<Runnable> callbacks = new ArrayList<>();
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<DeviceSwitchCoordinator.Outcome<String>> out = new AtomicReference<>();
        DeviceSwitchCoordinator<String> c = new DeviceSwitchCoordinator<>(worker, callbacks::add,
                (target, cancel) -> {
                    calls.incrementAndGet();
                    committed.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return true;  // committed switch still persists despite lifecycle cancel
                });
        check(c.submit("D93", o -> { }), "submit");
        check(committed.await(5, TimeUnit.SECONDS), "committed");
        c.shutdown();
        release.countDown();
        long deadline = System.currentTimeMillis() + 3000;
        while (callbacks.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10);
        check(callbacks.size() == 1, "one callback after destroy: " + callbacks.size());
        check(!c.isInFlight(), "in-flight cleared");
        callbacks.remove(0).run();
        check(callbacks.isEmpty(), "no duplicate callback");
        check(calls.get() == 1, "one action call");
        worker.shutdownNow();
    }
}