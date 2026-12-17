// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The boot guard: the single launch-control flow Kernel.boot uses before a new ikernel may
 * start. It refreshes the root's IOKit registry with this build's fwprep, validates the
 * registry/identity/SystemVersion structurally with fwprep's own parser, lets camera
 * preparation run, validates again, and only then calls the launcher (the ikernel start
 * entry). A refresh failure of any kind - missing binary, cannot execute, non-zero exit,
 * timeout, interrupt, I/O error - or an inconsistent/missing version configuration never
 * reaches the launcher.
 *
 * The class is plain Java (no Android imports) so the production control flow can be
 * exercised on the host with real processes and fakes (tests/host/BootGuardTest.java).
 */
final class BootGuard {
    static final long DEFAULT_TIMEOUT_MS = 30_000;
    static final long TERMINATE_GRACE_MS = 5_000;

    enum Outcome { ALREADY_RUNNING, STARTED, FAILED }

    static final class Result {
        final Outcome outcome;
        final String detail;

        private Result(Outcome outcome, String detail) {
            this.outcome = outcome;
            this.detail = detail;
        }

        static Result of(Outcome outcome, String detail) { return new Result(outcome, detail); }
    }

    interface ProcessStarter {
        Process start(List<String> command, File log) throws IOException;
    }

    interface Logger {
        void warn(String message);
        default void info(String message) { }
    }

    interface Running {
        boolean isRunning();
    }

    interface Step {
        void run() throws Exception;
    }

    interface Launcher {
        void launch() throws IOException;
    }

    /** One attempt's inputs and side effects. All fields except optional actions are required. */
    static final class Plan {
        File fwprep;                  // the libfwprep.so to execute; must exist
        List<String> registryCommand; // fwprep registry -root ROOT -device MODEL [TREE]
        List<String> verifyCommand;   // fwprep verify -root ROOT -device MODEL
        File registryLog;
        File verifyLog;
        String registryLogLabel;      // display path for diagnostics, e.g. files/ios18/fwprep-registry.log
        String verifyLogLabel;
        long timeoutMs = DEFAULT_TIMEOUT_MS;
        long terminateGraceMs = TERMINATE_GRACE_MS;
        Running alreadyRunning;       // another system answers on the panel link: do not start another
        Runnable beforePrepare;       // called after the running check, before version preparation
        Runnable prepareRoot;         // best-effort non-version files (audio/daemons/etc.)
        Step cameraPrep;              // best-effort camera preparation; may rewrite the registry
        Launcher launch;              // the ikernel start entry: called only when all guards pass
        ProcessStarter starter = BootGuard::startProcess;
        Logger logger = new Logger() {
            @Override public void warn(String message) { }
        };
    }

    // A child that timed out and could not be confirmed dead is remembered: a later retry must
    // not start a second refresh while the old one may still be running.
    private static volatile Process unresolved;

    private BootGuard() { }

    static Result run(Plan plan) {
        if (plan.alreadyRunning != null) {
            try {
                if (plan.alreadyRunning.isRunning()) {
                    return Result.of(Outcome.ALREADY_RUNNING, "system already running; not starting another");
                }
            } catch (RuntimeException e) {
                return fail(plan, "cannot determine whether a system is running: " + e.getMessage());
            }
        }
        if (!checkUnresolved(plan)) return Result.of(Outcome.FAILED, unresolvedDetail(plan));
        if (plan.fwprep == null || !plan.fwprep.isFile()) {
            return fail(plan, "fwprep binary missing (" + (plan.fwprep == null ? "null" : plan.fwprep.getPath()) + ")");
        }
        if (plan.registryCommand == null || plan.registryCommand.isEmpty() || plan.verifyCommand == null || plan.verifyCommand.isEmpty()) {
            return fail(plan, "boot guard misconfigured: missing registry or verify command");
        }
        try {
            if (plan.beforePrepare != null) plan.beforePrepare.run();
        } catch (RuntimeException e) {
            return fail(plan, "boot preparation failed: " + message(e));
        }
        try {
            if (plan.prepareRoot != null) plan.prepareRoot.run();
        } catch (RuntimeException e) {
            plan.logger.warn("boot guard: non-version preparation failed: " + message(e));
        }

        Command refresh = runCommand(plan, "registry refresh", plan.registryCommand, plan.registryLog,
                plan.registryLogLabel);
        if (!refresh.ok) return fail(plan, "registry refresh failed: " + refresh.detail);

        Command firstCheck = runCommand(plan, "version check", plan.verifyCommand, plan.verifyLog,
                plan.verifyLogLabel);
        if (!firstCheck.ok) return fail(plan, "version check failed after registry refresh: " + firstCheck.detail);

        if (plan.cameraPrep != null) {
            try {
                plan.cameraPrep.run();
            } catch (Exception e) {
                plan.logger.warn("boot guard: camera preparation failed (continuing to verify metadata): " + message(e));
            }
        }

        Command secondCheck = runCommand(plan, "post-camera version check", plan.verifyCommand, plan.verifyLog,
                plan.verifyLogLabel);
        if (!secondCheck.ok) return fail(plan, "version check failed after camera preparation: " + secondCheck.detail);

        if (plan.launch == null) return fail(plan, "boot guard misconfigured: no ikernel launcher");
        try {
            plan.launch.launch();
        } catch (IOException e) {
            return fail(plan, "cannot start ikernel: " + message(e));
        } catch (RuntimeException e) {
            return fail(plan, "cannot start ikernel: " + message(e));
        }
        return Result.of(Outcome.STARTED, "guards passed; ikernel started");
    }

    private static final class Command {
        final boolean ok;
        final String detail;
        Command(boolean ok, String detail) { this.ok = ok; this.detail = detail; }
    }

    private static Command runCommand(Plan plan, String name, List<String> command, File log, String logLabel) {
        if (Thread.currentThread().isInterrupted()) {
            return new Command(false, "execution thread was interrupted before " + name + " started; not starting it");
        }
        Process p;
        try {
            if (log != null && log.getParentFile() != null && !log.getParentFile().isDirectory()) {
                log.getParentFile().mkdirs();
            }
            p = plan.starter.start(command, log);
        } catch (IOException e) {
            return new Command(false, "cannot execute fwprep for " + name + ": " + message(e) + logSuffix(logLabel));
        }
        if (p == null) return new Command(false, "process runner returned no process for " + name);

        boolean exited;
        try {
            exited = p.waitFor(plan.timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            String term = terminate(p, plan.terminateGraceMs);
            if (term == null) {
                unresolved = p;
                plan.logger.warn("boot guard: " + name + " interrupted; child could not be confirmed exited; refusing to start ikernel");
                return new Command(false, "interrupted while running; could not confirm child exit; refusing to continue" + logSuffix(logLabel));
            }
            plan.logger.warn("boot guard: " + name + " interrupted; " + term);
            return new Command(false, "execution thread interrupted; " + term + logSuffix(logLabel));
        }
        if (!exited) {
            plan.logger.warn("boot guard: " + name + " timed out after " + plan.timeoutMs + " ms; terminating child");
            String term = terminate(p, plan.terminateGraceMs);
            if (term == null) {
                unresolved = p;
                plan.logger.warn("boot guard: " + name + " child could not be confirmed exited; refusing to start ikernel");
                return new Command(false, "timed out after " + plan.timeoutMs + " ms; could not confirm child exit; refusing to continue" + logSuffix(logLabel));
            }
            plan.logger.warn("boot guard: " + name + " " + term);
            return new Command(false, "timed out after " + plan.timeoutMs + " ms; " + term + logSuffix(logLabel));
        }
        if (Thread.currentThread().isInterrupted()) {
            // The wait may have completed while the thread was interrupted: still do not start
            // ikernel after an interrupt (the child has exited here).
            return new Command(false, "execution thread interrupted; " + name + " exited; refusing to start ikernel" + logSuffix(logLabel));
        }
        int code;
        try {
            code = p.exitValue();
        } catch (IllegalThreadStateException e) {
            return new Command(false, name + " reported exited but is still running; refusing to continue" + logSuffix(logLabel));
        }
        if (code != 0) {
            String tail = tail(log, 240);
            return new Command(false, "fwprep exited with status " + code + (tail.isEmpty() ? "" : ": " + tail) + logSuffix(logLabel));
        }
        return new Command(true, "ok");
    }

    /** Terminate the child and confirm it exited; null when its exit cannot be confirmed. */
    static String terminate(Process p) { return terminate(p, TERMINATE_GRACE_MS); }

    static String terminate(Process p, long graceMs) {
        if (p == null) return "no child process";
        if (!p.isAlive()) return "child had already exited";
        p.destroy();
        if (awaitExit(p, graceMs)) return "child terminated";
        p.destroyForcibly();
        if (awaitExit(p, graceMs)) return "child force-killed";
        return null;
    }

    /**
     * Wait for exit without losing the interrupt status: destroy/waitFor on an interrupted
     * thread would throw immediately, so the flag is cleared while the child is confirmed
     * gone and restored afterwards.
     */
    private static boolean awaitExit(Process p, long timeoutMs) {
        boolean wasInterrupted = Thread.interrupted();
        try {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (true) {
                if (!p.isAlive()) return true;
                long remain = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remain <= 0) return !p.isAlive();
                try {
                    if (p.waitFor(Math.min(remain, 100), TimeUnit.MILLISECONDS)) return true;
                } catch (InterruptedException e) {
                    wasInterrupted = true;
                }
            }
        } finally {
            if (wasInterrupted) Thread.currentThread().interrupt();
        }
    }

    private static boolean checkUnresolved(Plan plan) {
        Process old = unresolved;
        if (old == null) return true;
        if (old.isAlive()) return false;
        unresolved = null;
        return true;
    }

    private static String unresolvedDetail(Plan plan) {
        String detail = "previous fwprep process is still running; refusing to start another or launch ikernel";
        plan.logger.warn("boot guard: " + detail);
        return detail;
    }

    private static Result fail(Plan plan, String detail) {
        plan.logger.warn("boot guard: " + detail);
        return Result.of(Outcome.FAILED, detail);
    }

    private static String logSuffix(String label) {
        return label == null || label.isEmpty() ? "" : " (see " + label + ")";
    }

    private static String message(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    /** Last non-empty lines of the command's log, bounded, for a useful failure detail. */
    static String tail(File log, int max) {
        if (log == null || !log.isFile()) return "";
        try (FileInputStream in = new FileInputStream(log)) {
            long len = in.getChannel().size();
            long from = Math.max(0, len - 4096);
            in.getChannel().position(from);
            byte[] b = new byte[(int) (len - from)];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            String[] lines = new String(b, 0, off, StandardCharsets.UTF_8).split("\n");
            StringBuilder out = new StringBuilder();
            for (int i = lines.length - 1; i >= 0 && out.length() < max; i--) {
                String line = lines[i].trim();
                if (line.isEmpty()) continue;
                if (out.length() > 0) out.insert(0, " | ");
                out.insert(0, line);
            }
            String s = out.toString();
            return s.length() > max ? s.substring(s.length() - max) : s;
        } catch (IOException e) {
            return "";
        }
    }

    static Process startProcess(List<String> command, File log) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (log != null) {
            pb.redirectErrorStream(true);
            pb.redirectOutput(log);
        }
        return pb.start();
    }
}
