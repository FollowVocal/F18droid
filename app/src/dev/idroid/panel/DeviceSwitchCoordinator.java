// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs one device switch at a time on a worker executor and delivers its outcome through
 * a caller-supplied executor (the UI thread for SettingsActivity). Single-flight: while a
 * switch is running, further submissions are rejected so rapid taps cannot kill/boot twice.
 *
 * <p>Cancellation is honoured only before the action commits (before the old guest is
 * stopped). Once Kernel.switchTo has stopped the old guest it always finishes persisting
 * the target selection, because stopping the guest without recording the new device would
 * leave the persisted choice out of step with the actual guest state. Destroying the
 * Activity asks for cancellation and shuts the worker down gracefully; an already committed
 * switch still completes in the background, while its UI callback is ignored by the
 * Activity's lifecycle check.
 */
final class DeviceSwitchCoordinator<T> {
    interface Action<T> {
        /**
         * Performs the switch on a worker thread. Returns true only when the target was
         * actually switched to and persisted. May throw on I/O or configuration failure.
         */
        boolean switchTo(T target, Cancellation cancel) throws Exception;
    }

    interface Listener<T> {
        void onFinished(Outcome<T> outcome);
    }

    static final class Cancellation {
        private final AtomicBoolean cancelled = new AtomicBoolean();

        boolean isCancelled() { return cancelled.get(); }

        void cancel() { cancelled.set(true); }
    }

    static final class Outcome<T> {
        final T target;
        final boolean ok;
        final boolean cancelled;
        final String error;
        /** Typed panel probe failure for a pre-commit refusal, null for other outcomes. */
        final PanelProbeResult probeResult;

        Outcome(T target, boolean ok, boolean cancelled, String error) {
            this(target, ok, cancelled, error, null);
        }

        Outcome(T target, boolean ok, boolean cancelled, String error, PanelProbeResult probeResult) {
            this.target = target;
            this.ok = ok;
            this.cancelled = cancelled;
            this.error = error;
            this.probeResult = probeResult;
        }
    }

    private final Executor worker;
    private final Executor callback;
    private final Action<T> action;
    private final AtomicBoolean inFlight = new AtomicBoolean();
    private final AtomicReference<Cancellation> active = new AtomicReference<>();
    private final AtomicBoolean shutdown = new AtomicBoolean();

    DeviceSwitchCoordinator(Executor worker, Executor callback, Action<T> action) {
        if (worker == null || callback == null || action == null) throw new NullPointerException();
        this.worker = worker;
        this.callback = callback;
        this.action = action;
    }

    /** Returns false when a switch is already running, shutdown, or rejected. */
    boolean submit(final T target, final Listener<T> listener) {
        if (target == null || shutdown.get()) return false;
        if (!inFlight.compareAndSet(false, true)) return false;
        final Cancellation cancellation = new Cancellation();
        active.set(cancellation);
        try {
            worker.execute(() -> run(target, cancellation, listener));
            return true;
        } catch (RejectedExecutionException e) {
            active.compareAndSet(cancellation, null);
            inFlight.set(false);
            return false;
        }
    }

    private void run(T target, Cancellation cancellation, Listener<T> listener) {
        Outcome<T> outcome;
        if (cancellation.isCancelled()) {
            outcome = new Outcome<>(target, false, true, "cancelled before switch started");
        } else {
            try {
                boolean ok = action.switchTo(target, cancellation);
                outcome = ok
                        ? new Outcome<>(target, true, false, null)
                        : new Outcome<>(target, false, cancellation.isCancelled(),
                                "switch did not complete");
            } catch (Exception e) {
                String message = e.getMessage();
                if (message == null || message.isEmpty()) message = e.getClass().getSimpleName();
                PanelProbeResult probe = e instanceof PanelProbeException
                        ? ((PanelProbeException) e).result : null;
                outcome = new Outcome<>(target, false, false, message, probe);
            }
        }
        active.compareAndSet(cancellation, null);
        inFlight.set(false);
        final Outcome<T> result = outcome;
        callback.execute(() -> {
            if (listener != null) listener.onFinished(result);
        });
    }

    /** Requests cancellation of the active switch, if it has not committed yet. */
    void cancel() {
        Cancellation current = active.get();
        if (current != null) current.cancel();
    }

    boolean isInFlight() { return inFlight.get(); }

    /**
     * Stops accepting new switches and requests cancellation. A running worker task is
     * allowed to finish (ExecutorService.shutdown, not an interrupt), so a committed switch
     * can still persist its target selection after the Activity goes away.
     */
    void shutdown() {
        shutdown.set(true);
        cancel();
        if (worker instanceof ExecutorService) ((ExecutorService) worker).shutdown();
    }
}