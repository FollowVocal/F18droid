package dev.idroid.panel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * R116.8-B experimental, host-testable model of the GPU driver initialisation state machine.
 *
 * <p>It is intentionally free of Android imports so it can be compiled and tested on the build
 * host. The production {@link Gpu} class keeps its existing default order until the integration is
 * deliberately enabled; this file only encodes the upstream #1550/#1703/#2930/#3425 policy in a
 * form that can be unit-tested attempt by attempt.
 */
final class GpuInitPolicy {
    enum Driver {
        SYSTEM("system", "the device's driver"),
        TURNIP("turnip", "Turnip"),
        PANVK("panvk", "PanVK");
        final String id, label;
        Driver(String id, String label) { this.id = id; this.label = label; }
    }

    enum DriverMode { AUTO, TURNIP, PANVK, SYSTEM }

    enum Device { PHONE, PAD, WATCH, MAC }

    enum Probe {
        YES(true), EXPERIMENTAL(true), APPS(true), SERVICES(true), CPU(false);
        final boolean gpu;
        Probe(boolean gpu) { this.gpu = gpu; }
        boolean cpuRendering() { return !gpu; }
    }

    static final class Attempt {
        final Driver driver;
        final boolean small, adapt;
        final Probe probe;
        Attempt(Driver driver, boolean small, boolean adapt, Probe probe) {
            this.driver = driver; this.small = small; this.adapt = adapt; this.probe = probe;
        }
        String mode() { return adapt ? "adapt" : small ? "small" : ""; }
        @Override public String toString() { return driver.id + (mode().isEmpty() ? "" : ":" + mode()); }
    }

    /** One fresh initialisation's private state. Never shared between init() calls. */
    static final class Session {
        final int id;
        int socketSeq;       // models per-attempt socket name / temp directory namespace
        Attempt current;
        boolean ownerFinished;
        Session(int id) { this.id = id; }
        int openAttemptSocket(Attempt a) {
            // Each attempt gets a fresh descriptor even if a previous attempt failed half-way.
            current = a;
            ownerFinished = false;
            return id * 1000 + (++socketSeq);
        }
        void closeAttemptSocket(int fd) { if (fd > 0) ownerFinished = true; }
    }

    interface HostRunner {
        /** Returns true when this attempt took the device; false on host load/floor/probe failure. */
        boolean run(Attempt attempt, Session session, int attemptIndex) throws Exception;
    }

    static final class InitResult {
        final boolean ok;
        final Attempt chosen;
        final List<Attempt> attempted;
        final String failure;
        InitResult(boolean ok, Attempt chosen, List<Attempt> attempted, String failure) {
            this.ok = ok; this.chosen = chosen; this.attempted = attempted; this.failure = failure;
        }
    }

    static boolean includePanvk(boolean packaged, boolean maliKbase, DriverMode mode) {
        return packaged && (maliKbase || mode == DriverMode.PANVK);
    }

    /**
     * R118.2: whether the bundled Turnip driver is a valid candidate for this device.
     * Turnip is Mesa's Adreno driver; on MediaTek/Mali/Immortalis and other non-KGSL GPUs it
     * must never be forced (the system driver stays in charge).
     */
    static boolean turnipCompatible(boolean packaged, boolean adreno) {
        return packaged && adreno;
    }

    /** R118.2: PanVK is only a candidate when bundled and the device has a Mali kbase node. */
    static boolean panvkCompatible(boolean packaged, boolean maliKbase) {
        return packaged && maliKbase;
    }

    /**
     * R118.2: a saved preference that is no longer supported (e.g. prefs carried over from an
     * Adreno device to a Mali device, or a package without the bundled library) falls back to
     * Automatic instead of forcing an incompatible driver.
     */
    static DriverMode effectiveDriverMode(DriverMode saved, boolean turnipSupported, boolean panvkSupported) {
        if (saved == null) return DriverMode.AUTO;
        if (saved == DriverMode.TURNIP && !turnipSupported) return DriverMode.AUTO;
        if (saved == DriverMode.PANVK && !panvkSupported) return DriverMode.AUTO;
        return saved;
    }

    /**
     * R118.2: the candidate list before user preference ordering. User preference never creates
     * a candidate that is absent or incompatible with the device GPU.
     */
    static List<Driver> availableDrivers(boolean shim, boolean turnipPackaged, boolean panvkPackaged,
                                         boolean adreno, boolean maliKbase, DriverMode pref) {
        List<Driver> available = new ArrayList<>();
        available.add(Driver.SYSTEM);
        if (!shim) return available;
        if (turnipCompatible(turnipPackaged, adreno)) available.add(Driver.TURNIP);
        if (includePanvk(panvkPackaged && maliKbase, maliKbase, pref)) available.add(Driver.PANVK);
        return available;
    }

    static List<Driver> orderDrivers(List<Driver> available, DriverMode pref, boolean preferTurnip,
                                     List<String> saved, String currentStamp) {
        List<Driver> order = new ArrayList<>(available);
        if (pref == DriverMode.SYSTEM) {
            // Explicit system-only: never silently load a bundled Mesa driver instead.
            List<Driver> system = new ArrayList<>();
            if (order.contains(Driver.SYSTEM)) system.add(Driver.SYSTEM);
            return system;
        }
        Driver chosen = pref == DriverMode.TURNIP ? Driver.TURNIP
                : pref == DriverMode.PANVK ? Driver.PANVK : null;
        if (chosen != null && order.remove(chosen)) {
            order.add(0, chosen);
            return order;
        }
        if (preferTurnip && order.remove(Driver.TURNIP)) {
            order.add(0, Driver.TURNIP);
        } else if (saved.size() >= 2 && currentStamp.equals(saved.get(1))) {
            for (Driver d : order) {
                if (d.id.equals(saved.get(0))) {
                    order.remove(d);
                    order.add(0, d);
                    break;
                }
            }
        }
        return order;
    }

    static List<Attempt> attempts(Device device, List<Driver> drivers, boolean shim, boolean appsOnly, boolean cpu) {
        List<Attempt> order = attempts(device, drivers, shim, appsOnly);
        if (!cpu) order.removeIf(a -> a.probe.cpuRendering());
        return order;
    }

    static List<Attempt> attempts(Device device, List<Driver> drivers, boolean shim, boolean appsOnly) {
        List<Attempt> order = new ArrayList<>();
        for (Driver driver : drivers) {
            Probe mode = driver == Driver.PANVK ? Probe.EXPERIMENTAL : Probe.YES;
            order.add(new Attempt(driver, false, false, appsOnly ? Probe.APPS : mode));
        }
        boolean panvkBeforeSystem = drivers.indexOf(Driver.PANVK) >= 0
                && drivers.indexOf(Driver.PANVK) < drivers.indexOf(Driver.SYSTEM);
        if (device != Device.WATCH) {
            for (Driver driver : drivers) {
                if (driver == Driver.SYSTEM && (device == Device.PHONE || device == Device.PAD))
                    order.add(new Attempt(Driver.SYSTEM, true, false, appsOnly ? Probe.APPS : Probe.YES));
                else if (driver == Driver.PANVK && panvkBeforeSystem)
                    order.add(new Attempt(driver, true, false, appsOnly ? Probe.APPS : Probe.EXPERIMENTAL));
            }
        }
        if (shim && device == Device.PHONE)
            order.add(new Attempt(Driver.SYSTEM, true, true, Probe.APPS));
        for (Driver driver : drivers) {
            if (device == Device.WATCH)
                order.add(new Attempt(driver, true, false, Probe.APPS));
            else if (driver == Driver.PANVK) {
                if (!panvkBeforeSystem)
                    order.add(new Attempt(driver, true, false, appsOnly ? Probe.APPS : Probe.EXPERIMENTAL));
            } else if (device == Device.PHONE && driver != Driver.SYSTEM)
                order.add(new Attempt(driver, true, false, Probe.SERVICES));
        }
        if (shim && device != Device.PHONE)
            order.add(new Attempt(Driver.SYSTEM, true, true, device == Device.MAC ? Probe.YES : Probe.APPS));
        return order;
    }

    static void promoteRemembered(List<Attempt> order, List<String> record, String currentStamp) {
        if (order.isEmpty() || record.size() < 3 || !currentStamp.equals(record.get(1))) return;
        String savedDriver = record.get(0), savedMode = record.get(2);
        if (savedMode.isEmpty() || !order.get(0).driver.id.equals(savedDriver)) return;
        for (int i = 1; i < order.size(); i++) {
            Attempt a = order.get(i);
            if (a.driver.id.equals(savedDriver) && a.mode().equals(savedMode)) {
                order.remove(i);
                order.add(0, a);
                return;
            }
        }
    }

    /**
     * Runs the attempts in order in a brand-new Session. Each failed attempt's socket/context is
     * closed before the next attempt opens its own; a failed run never mutates the input lists or
     * any previously returned InitResult.
     */
    static InitResult initialise(int sessionId, List<Attempt> plan, HostRunner runner) {
        if (plan == null || plan.isEmpty())
            return new InitResult(false, null, Collections.emptyList(), "no attempts");
        Session session = new Session(sessionId);
        List<Attempt> tried = new ArrayList<>();
        for (int i = 0; i < plan.size(); i++) {
            Attempt a = plan.get(i);
            int fd = session.openAttemptSocket(a);
            boolean ok;
            try {
                ok = runner != null && runner.run(a, session, i);
            } catch (Exception e) {
                ok = false;
            }
            session.closeAttemptSocket(fd);
            tried.add(a);
            if (ok) return new InitResult(true, a, tried, null);
        }
        return new InitResult(false, null, tried, "all attempts failed");
    }
}
