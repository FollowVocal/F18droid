// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure state machine for Wi-Fi scan arbitration, freshness and local request throttling
 * (R117.1.2.1, extended in R117.1.2.2, R117.1.2.3 and R117.1.2.4).
 *
 * R117.1.2.4 adds a foreground-first scheduler / scan-budget manager:
 *  - Guest background startScan() is rate-limited to one dispatch per 120s and is
 *    additionally gated by an application-level 4-scans-per-120s budget that reserves
 *    two slots for explicit user scans.
 *  - User foreground requests have the highest priority, are never satisfied by a fresh
 *    Guest cache in production, and pause background dispatches during the request and
 *    for a short protection window after it.
 *  - Local budget deferral and Android system throttling remain distinct outcomes.
 *  - A failed user request can be retried once; its original request record is preserved.
 *
 * Guest background scans and user foreground scans are tracked as distinct request
 * sources. Only the user foreground source owns the 10-second user cooldown, so the
 * guest's periodic scans cannot consume or push out the user's scan slot. At most one
 * Android scan task is active at a time: a request arriving during an active task is
 * coalesced onto it.
 *
 * WifiManager.startScan() returning true only means Android accepted the request; it
 * does not prove getScanResults() contains new data. A result is published as fresh
 * only after SCAN_RESULTS_AVAILABLE_ACTION reports resultsUpdated=true and, when the
 * table is non-empty, its newest ScanResult.timestamp is newer than the baseline captured
 * for that scan request. Cached tables and system-throttled broadcasts are never
 * presented as a new scan. Publication generations prevent an older snapshot finishing
 * late from overwriting a newer table.
 *
 * No Android imports: offline tests exercise every transition.
 */
final class WifiScanResultGate {
    // Legacy user cooldown; retained in production.
    static final long DEFAULT_MIN_INTERVAL_MS = 10_000L;
    // Production: an explicit user refresh never reuses a fresh Guest cache.
    static final long DEFAULT_USER_FRESH_REUSE_MS = 0L;
    static final long DEFAULT_GUEST_FRESH_REUSE_MS = 30_000L;
    // R117.1.2.4: Guest background actual startScan() minimum interval (initial conservative value).
    static final long DEFAULT_GUEST_MIN_INTERVAL_MS = 120_000L;

    // R117.1.2.4 foreground-first scan budget policy.
    static final long DEFAULT_FOREGROUND_GUARD_MS = 30_000L;
    static final long DEFAULT_BUDGET_WINDOW_MS = 120_000L;
    static final int DEFAULT_FOREGROUND_BUDGET = 4;
    static final int DEFAULT_FOREGROUND_RESERVED_SLOTS = 2;
    static final int DEFAULT_MAX_BACKGROUND_PER_WINDOW = 1;
    static final int DEFAULT_MAX_USER_RETRIES = 1;
    static final long DEFAULT_RETRY_WINDOW_MS = 120_000L;

    // Request sources.
    static final int SOURCE_NONE = 0;
    static final int SOURCE_GUEST_BACKGROUND = 1;
    static final int SOURCE_USER_FOREGROUND = 2;
    // Fresh-table attribution for unsolicited platform/other-app broadcasts.
    static final int FRESH_SOURCE_EXTERNAL = 3;

    // Decisions returned by request(source, nowMs).
    static final int DECISION_START = 0;
    static final int DECISION_COALESCE = 1;
    static final int DECISION_REUSE_CACHE = 2;
    static final int DECISION_USER_THROTTLED = 3;
    static final int DECISION_DEFER_BACKGROUND = 4;
    static final int DECISION_INVALID = 5;
    static final int DECISION_LOCAL_BUDGET_DEFERRED = 6;
    static final int DECISION_RETRY_EXHAUSTED = 7;

    // Broadcast/publication outcomes (0..4 keep the R117.1.2.1 values).
    static final int RESULT_NONE = 0;
    static final int RESULT_FRESH = 1;
    static final int RESULT_EMPTY_FRESH = 2;
    static final int RESULT_CACHE = 3;
    static final int RESULT_THROTTLED = 4;
    // R117.1.2.2: same value as RESULT_THROTTLED, named by cause for the UI/API.
    static final int RESULT_SYSTEM_THROTTLED = RESULT_THROTTLED;
    static final int RESULT_STALE_IGNORED = 5;
    static final int RESULT_CACHE_REUSED = 6;
    static final int RESULT_TIMEOUT = 7;
    static final int RESULT_CANCELLED = 8;
    static final int RESULT_START_FAILED = 9;
    static final int RESULT_LOCAL_THROTTLED = 10;
    static final int RESULT_DEFERRED = 11;
    static final int RESULT_LOCAL_BUDGET_DEFERRED = 12;
    static final int RESULT_RETRY_EXHAUSTED = 13;

    private static final int MAX_HISTORY = 128;

    static final class RequestRecord {
        final long id;
        final int source;
        final long requestAtMs;
        final long baselineTimestampMs;
        long dispatchAtMs = -1L;
        int resultGeneration = -1;
        int completionStatus = RESULT_NONE;
        long cachedAtMs = -1L;
        boolean active;
        boolean coalesced;
        int retryAttempt;
        long retryOfId = -1L;

        RequestRecord(long id, int source, long requestAtMs, long baselineTimestampMs) {
            this.id = id;
            this.source = source;
            this.requestAtMs = requestAtMs;
            this.baselineTimestampMs = baselineTimestampMs;
        }
    }

    static final class RequestDecision {
        final int decision;
        final RequestRecord request;
        final int generation;
        final long cachedAtMs;
        final String reason;

        RequestDecision(int decision, RequestRecord request, int generation, long cachedAtMs) {
            this(decision, request, generation, cachedAtMs, null);
        }

        RequestDecision(int decision, RequestRecord request, int generation, long cachedAtMs,
                        String reason) {
            this.decision = decision;
            this.request = request;
            this.generation = generation;
            this.cachedAtMs = cachedAtMs;
            this.reason = reason;
        }
    }

    private final long minUserIntervalMs;
    private final long userFreshReuseMs;
    private final long guestFreshReuseMs;
    private final long guestMinIntervalMs;
    private final long foregroundGuardMs;
    private final long budgetWindowMs;
    private final int foregroundBudget;
    private final int foregroundReservedSlots;
    private final int maxBackgroundPerWindow;
    private final int maxUserRetries;
    private final long retryWindowMs;
    private final boolean foregroundFirst;

    private long lastUserRequestAtMs = Long.MIN_VALUE;
    private long lastGuestDispatchAtMs = Long.MIN_VALUE;
    private long lastResultTimestampMs = -1L;
    private long lastFreshAtMs = -1L;
    private boolean lastFreshHadResults;
    private int lastFreshSource = SOURCE_NONE;
    private long lastFreshRequestId = -1L;
    private int resultGeneration;
    private int publishedGeneration;

    private long foregroundGuardUntilMs = Long.MIN_VALUE;
    private long lastUserFailureAtMs = Long.MIN_VALUE;
    private long lastUserFailureRequestId = -1L;
    private int lastUserFailureRetryAttempt = 0;
    private final ArrayDeque<Long> dispatchTimes = new ArrayDeque<>();
    private final ArrayDeque<Long> backgroundDispatchTimes = new ArrayDeque<>();

    private RequestRecord active;
    private final List<RequestRecord> coalesced = new ArrayList<>();
    private final ArrayDeque<RequestRecord> history = new ArrayDeque<>();
    private long nextRequestId = 1L;

    /** Production R117.1.2.4 policy: foreground-first budget management. */
    WifiScanResultGate() {
        this(DEFAULT_MIN_INTERVAL_MS, DEFAULT_USER_FRESH_REUSE_MS,
                DEFAULT_GUEST_FRESH_REUSE_MS, DEFAULT_GUEST_MIN_INTERVAL_MS,
                DEFAULT_FOREGROUND_GUARD_MS, DEFAULT_BUDGET_WINDOW_MS,
                DEFAULT_FOREGROUND_BUDGET, DEFAULT_FOREGROUND_RESERVED_SLOTS,
                DEFAULT_MAX_BACKGROUND_PER_WINDOW, DEFAULT_MAX_USER_RETRIES,
                DEFAULT_RETRY_WINDOW_MS, true);
    }

    /** Compatibility constructor retained for the R117.1.2.1/R117.1.2.2 regression tests. */
    WifiScanResultGate(long minIntervalMs) {
        this(minIntervalMs, 5_000L, DEFAULT_GUEST_FRESH_REUSE_MS, 10_000L);
    }

    /** Compatibility constructor; legacy series windows without the R117.1.2.4 budget. */
    WifiScanResultGate(long minUserIntervalMs, long userFreshReuseMs,
                       long guestFreshReuseMs, long guestMinIntervalMs) {
        this(minUserIntervalMs, userFreshReuseMs, guestFreshReuseMs, guestMinIntervalMs,
                0L, 0L, Integer.MAX_VALUE, 0, Integer.MAX_VALUE,
                Integer.MAX_VALUE, 0L, false);
    }

    private WifiScanResultGate(long minUserIntervalMs, long userFreshReuseMs,
                               long guestFreshReuseMs, long guestMinIntervalMs,
                               long foregroundGuardMs, long budgetWindowMs,
                               int foregroundBudget, int foregroundReservedSlots,
                               int maxBackgroundPerWindow, int maxUserRetries,
                               long retryWindowMs, boolean foregroundFirst) {
        this.minUserIntervalMs = Math.max(0L, minUserIntervalMs);
        this.userFreshReuseMs = Math.max(0L, userFreshReuseMs);
        this.guestFreshReuseMs = Math.max(0L, guestFreshReuseMs);
        this.guestMinIntervalMs = Math.max(0L, guestMinIntervalMs);
        this.foregroundGuardMs = Math.max(0L, foregroundGuardMs);
        this.budgetWindowMs = Math.max(0L, budgetWindowMs);
        this.foregroundBudget = Math.max(1, foregroundBudget);
        this.foregroundReservedSlots = Math.max(0,
                Math.min(this.foregroundBudget, foregroundReservedSlots));
        this.maxBackgroundPerWindow = Math.max(0, maxBackgroundPerWindow);
        this.maxUserRetries = Math.max(0, maxUserRetries);
        this.retryWindowMs = Math.max(0L, retryWindowMs);
        this.foregroundFirst = foregroundFirst;
    }

    private void remember(RequestRecord record) {
        history.addLast(record);
        while (history.size() > MAX_HISTORY) history.removeFirst();
    }

    private RequestRecord newRecord(int source, long nowMs) {
        RequestRecord r = new RequestRecord(nextRequestId++, source, nowMs, lastResultTimestampMs);
        remember(r);
        return r;
    }

    synchronized boolean withinThrottle(long nowMs) {
        return withinUserThrottle(nowMs);
    }

    synchronized boolean withinUserThrottle(long nowMs) {
        return lastUserRequestAtMs != Long.MIN_VALUE
                && nowMs - lastUserRequestAtMs < minUserIntervalMs;
    }

    synchronized boolean withinGuestMinInterval(long nowMs) {
        return lastGuestDispatchAtMs != Long.MIN_VALUE
                && nowMs - lastGuestDispatchAtMs < guestMinIntervalMs;
    }

    synchronized boolean withinForegroundGuard(long nowMs) {
        return foregroundGuardUntilMs != Long.MIN_VALUE && nowMs < foregroundGuardUntilMs;
    }

    synchronized long foregroundGuardUntilMs() {
        return foregroundGuardUntilMs;
    }

    private void pruneBudget(long nowMs) {
        if (budgetWindowMs <= 0L) {
            dispatchTimes.clear();
            backgroundDispatchTimes.clear();
            return;
        }
        long cutoff = nowMs - budgetWindowMs;
        while (!dispatchTimes.isEmpty() && dispatchTimes.peekFirst() <= cutoff)
            dispatchTimes.removeFirst();
        while (!backgroundDispatchTimes.isEmpty()
                && backgroundDispatchTimes.peekFirst() <= cutoff)
            backgroundDispatchTimes.removeFirst();
    }

    synchronized int dispatchCountInWindow(long nowMs) {
        pruneBudget(nowMs);
        return dispatchTimes.size();
    }

    synchronized int backgroundDispatchCountInWindow(long nowMs) {
        pruneBudget(nowMs);
        return backgroundDispatchTimes.size();
    }

    private void recordDispatch(long nowMs, int source) {
        pruneBudget(nowMs);
        if (budgetWindowMs > 0L) {
            dispatchTimes.addLast(nowMs);
            if (source == SOURCE_GUEST_BACKGROUND)
                backgroundDispatchTimes.addLast(nowMs);
        }
    }

    /**
     * R117.1.2.1-compatible entry point: an accepted user foreground scan request.
     * Kept for the earlier policy tests and simple callers.
     */
    synchronized boolean beginRequest(long nowMs) {
        RequestDecision d = requestLocked(SOURCE_USER_FOREGROUND, nowMs);
        return d.decision == DECISION_START || d.decision == DECISION_COALESCE
                || d.decision == DECISION_REUSE_CACHE;
    }

    synchronized RequestDecision request(int source, long nowMs) {
        if (source != SOURCE_GUEST_BACKGROUND && source != SOURCE_USER_FOREGROUND) {
            return new RequestDecision(DECISION_INVALID, null, resultGeneration, -1L, "invalid_source");
        }
        return requestLocked(source, nowMs);
    }

    private RequestDecision requestLocked(int source, long nowMs) {
        if (source == SOURCE_USER_FOREGROUND && withinUserThrottle(nowMs)) {
            // A rejected repeat does not move the cooldown timestamp.
            RequestRecord rejected = newRecord(source, nowMs);
            rejected.completionStatus = RESULT_LOCAL_THROTTLED;
            return new RequestDecision(DECISION_USER_THROTTLED, rejected, resultGeneration,
                    -1L, "user_cooldown");
        }

        int retryAttempt = 0;
        long retryOfId = -1L;
        if (source == SOURCE_USER_FOREGROUND && foregroundFirst
                && lastUserFailureAtMs != Long.MIN_VALUE
                && nowMs - lastUserFailureAtMs <= retryWindowMs) {
            retryAttempt = lastUserFailureRetryAttempt + 1;
            retryOfId = lastUserFailureRequestId;
            if (retryAttempt > maxUserRetries) {
                RequestRecord exhausted = newRecord(source, nowMs);
                exhausted.retryAttempt = retryAttempt;
                exhausted.retryOfId = retryOfId;
                exhausted.completionStatus = RESULT_RETRY_EXHAUSTED;
                return new RequestDecision(DECISION_RETRY_EXHAUSTED, exhausted,
                        resultGeneration, -1L, "retry_exhausted");
            }
        }
        if (source == SOURCE_USER_FOREGROUND) lastUserRequestAtMs = nowMs;

        RequestRecord rec = newRecord(source, nowMs);
        rec.retryAttempt = retryAttempt;
        rec.retryOfId = retryOfId;

        // One Android scan task at a time. Both sources may wait on the same real result.
        if (active != null) {
            rec.coalesced = true;
            coalesced.add(rec);
            return new RequestDecision(DECISION_COALESCE, rec, resultGeneration,
                    active.cachedAtMs, "active_scan");
        }

        // Reuse a genuinely fresh real result instead of spending another Android scan.
        // Production sets userFreshReuseMs=0: an explicit user refresh is never swallowed
        // by a recent Guest cache. The legacy compatibility constructors keep the old
        // non-zero user reuse window for the frozen R117.1.2.2 regression tests.
        long reuseWindow = source == SOURCE_USER_FOREGROUND ? userFreshReuseMs : guestFreshReuseMs;
        boolean reuseAllowed = source == SOURCE_GUEST_BACKGROUND || userFreshReuseMs > 0L;
        if (reuseAllowed && lastFreshHadResults && lastFreshAtMs >= 0L) {
            long age = nowMs - lastFreshAtMs;
            if (age >= 0L && age <= reuseWindow) {
                rec.completionStatus = RESULT_CACHE_REUSED;
                rec.resultGeneration = resultGeneration;
                rec.cachedAtMs = lastFreshAtMs;
                return new RequestDecision(DECISION_REUSE_CACHE, rec, resultGeneration,
                        lastFreshAtMs, "fresh_cache");
            }
        }

        if (source == SOURCE_GUEST_BACKGROUND) {
            if (foregroundFirst && withinForegroundGuard(nowMs)) {
                rec.completionStatus = RESULT_DEFERRED;
                return new RequestDecision(DECISION_DEFER_BACKGROUND, rec, resultGeneration,
                        -1L, "foreground_guard");
            }
            if (withinGuestMinInterval(nowMs)) {
                rec.completionStatus = RESULT_DEFERRED;
                return new RequestDecision(DECISION_DEFER_BACKGROUND, rec, resultGeneration,
                        -1L, "guest_min_interval");
            }
            if (foregroundFirst && budgetWindowMs > 0L) {
                pruneBudget(nowMs);
                if (backgroundDispatchTimes.size() >= maxBackgroundPerWindow) {
                    rec.completionStatus = RESULT_LOCAL_BUDGET_DEFERRED;
                    return new RequestDecision(DECISION_DEFER_BACKGROUND, rec, resultGeneration,
                            -1L, "background_window_cap");
                }
                int reservedFloor = foregroundBudget - foregroundReservedSlots;
                if (dispatchTimes.size() >= reservedFloor) {
                    rec.completionStatus = RESULT_LOCAL_BUDGET_DEFERRED;
                    return new RequestDecision(DECISION_DEFER_BACKGROUND, rec, resultGeneration,
                            -1L, "foreground_slots_reserved");
                }
            }
        } else if (foregroundFirst && budgetWindowMs > 0L) {
            pruneBudget(nowMs);
            if (dispatchTimes.size() >= foregroundBudget) {
                rec.completionStatus = RESULT_LOCAL_BUDGET_DEFERRED;
                return new RequestDecision(DECISION_LOCAL_BUDGET_DEFERRED, rec,
                        resultGeneration, -1L, "foreground_window_budget");
            }
        }

        active = rec;
        rec.active = true;
        rec.dispatchAtMs = nowMs;
        recordDispatch(nowMs, source);
        if (source == SOURCE_GUEST_BACKGROUND) {
            lastGuestDispatchAtMs = nowMs;
        } else if (foregroundFirst && foregroundGuardMs > 0L) {
            long until = nowMs + foregroundGuardMs;
            if (until > foregroundGuardUntilMs) foregroundGuardUntilMs = until;
        }
        return new RequestDecision(DECISION_START, rec, resultGeneration, -1L, "priority_start");
    }

    /**
     * Records the real WifiManager.startScan() result for a request that was granted
     * DECISION_START. A false result (or SecurityException from the caller) completes the
     * active task and any coalesced requests without inventing scan results.
     */
    synchronized boolean onPlatformStartResult(long requestId, boolean accepted, long nowMs) {
        if (active == null || active.id != requestId) return false;
        active.dispatchAtMs = nowMs;
        if (!accepted) {
            completeActive(RESULT_START_FAILED, resultGeneration, false, nowMs);
        }
        return accepted;
    }

    /** Captures the publication generation before reading Android's scan table. */
    synchronized int beginRead() {
        return resultGeneration;
    }

    synchronized int currentGeneration() {
        return resultGeneration;
    }

    synchronized long lastFreshAtMs() {
        return lastFreshAtMs;
    }

    synchronized long freshAgeMs(long nowMs) {
        if (!lastFreshHadResults || lastFreshAtMs < 0L) return -1L;
        return Math.max(0L, nowMs - lastFreshAtMs);
    }

    synchronized boolean hasFreshResults() {
        return lastFreshHadResults;
    }

    synchronized int lastFreshSource() {
        return lastFreshSource;
    }

    synchronized long lastFreshRequestId() {
        return lastFreshRequestId;
    }

    static String freshAttributionName(int source, long requestId) {
        if (requestId >= 0L && source == SOURCE_USER_FOREGROUND) return "user_request";
        if (requestId >= 0L && source == SOURCE_GUEST_BACKGROUND) return "guest_request";
        return "external_broadcast";
    }

    /** Marks the initial cached table as the timestamp baseline; it is never fresh. */
    synchronized void noteBaseline(long newestTimestampMs) {
        if (newestTimestampMs > lastResultTimestampMs) {
            lastResultTimestampMs = newestTimestampMs;
        }
    }

    synchronized long lastResultTimestampMs() {
        return lastResultTimestampMs;
    }

    synchronized boolean awaitingFresh() {
        return active != null;
    }

    synchronized RequestRecord activeRequest() {
        return active;
    }

    synchronized List<RequestRecord> requestHistory() {
        return Collections.unmodifiableList(new ArrayList<>(history));
    }

    synchronized RequestRecord lastRequest() {
        return history.peekLast();
    }

    synchronized long requestCount() {
        return nextRequestId - 1L;
    }

    /** Compatibility overload: reads the current generation (no stale-read simulation). */
    synchronized int acceptBroadcast(long nowMs, boolean resultsUpdated,
                                     boolean hasResults, long newestTimestampMs) {
        return acceptBroadcast(nowMs, resultsUpdated, hasResults, newestTimestampMs,
                resultGeneration);
    }

    /**
     * Handles SCAN_RESULTS_AVAILABLE_ACTION. resultsUpdated is Android's
     * WifiManager.EXTRA_RESULTS_UPDATED. hasResults refers to the filtered table and
     * newestTimestampMs is its greatest ScanResult.timestamp (elapsedRealtime microseconds,
     * despite the compatibility field name, or -1 when empty). readGeneration was captured
     * by beginRead() before getScanResults().
     */
    synchronized int acceptBroadcast(long nowMs, boolean resultsUpdated,
                                     boolean hasResults, long newestTimestampMs,
                                     int readGeneration) {
        RequestRecord activeRec = active;
        boolean expecting = activeRec != null;

        if (!resultsUpdated) {
            if (expecting) {
                completeActive(RESULT_SYSTEM_THROTTLED, resultGeneration, false, nowMs);
                return RESULT_SYSTEM_THROTTLED;
            }
            return RESULT_NONE;
        }

        // A snapshot read before a newer accepted publication must never win.
        if (readGeneration < resultGeneration) {
            return RESULT_STALE_IGNORED;
        }

        long baseline = expecting ? activeRec.baselineTimestampMs : lastResultTimestampMs;
        if (hasResults) {
            if (newestTimestampMs > baseline) {
                resultGeneration++;
                lastResultTimestampMs = newestTimestampMs;
                lastFreshAtMs = nowMs;
                lastFreshHadResults = true;
                lastFreshSource = expecting ? activeRec.source : FRESH_SOURCE_EXTERNAL;
                lastFreshRequestId = expecting ? activeRec.id : -1L;
                int generation = resultGeneration;
                if (expecting) completeActive(RESULT_FRESH, generation, true, nowMs);
                return RESULT_FRESH;
            }
            if (expecting) completeActive(RESULT_CACHE, resultGeneration, false, nowMs);
            return RESULT_CACHE;
        }

        if (!expecting) return RESULT_NONE;
        resultGeneration++;
        lastFreshAtMs = nowMs;
        lastFreshHadResults = false;
        lastFreshSource = activeRec.source;
        lastFreshRequestId = activeRec.id;
        int generation = resultGeneration;
        completeActive(RESULT_EMPTY_FRESH, generation, true, nowMs);
        return RESULT_EMPTY_FRESH;
    }

    private static boolean isUserFailureStatus(int status) {
        return status == RESULT_START_FAILED
                || status == RESULT_SYSTEM_THROTTLED
                || status == RESULT_TIMEOUT
                || status == RESULT_CACHE;
    }

    private void markUserCompletion(RequestRecord record, int status, long nowMs) {
        if (!foregroundFirst || record == null
                || record.source != SOURCE_USER_FOREGROUND || nowMs < 0L) return;
        if (isUserFailureStatus(status)) {
            lastUserFailureAtMs = nowMs;
            lastUserFailureRequestId = record.id;
            lastUserFailureRetryAttempt = record.retryAttempt;
        } else if (status == RESULT_FRESH || status == RESULT_EMPTY_FRESH) {
            lastUserFailureAtMs = Long.MIN_VALUE;
            lastUserFailureRequestId = -1L;
            lastUserFailureRetryAttempt = 0;
            if (foregroundGuardMs > 0L) {
                long until = nowMs + foregroundGuardMs;
                if (until > foregroundGuardUntilMs) foregroundGuardUntilMs = until;
            }
        }
    }

    private void completeActive(int status, int generation, boolean setRequestGeneration,
                                long nowMs) {
        RequestRecord finished = active;
        active = null;
        if (finished != null) {
            finished.active = false;
            finished.completionStatus = status;
            if (setRequestGeneration || finished.resultGeneration < 0) {
                finished.resultGeneration = generation;
            }
            markUserCompletion(finished, status, nowMs);
        }
        for (RequestRecord r : coalesced) {
            r.coalesced = false;
            r.completionStatus = status;
            if (setRequestGeneration || r.resultGeneration < 0) {
                r.resultGeneration = generation;
            }
            markUserCompletion(r, status, nowMs);
        }
        coalesced.clear();
    }

    /** Ends an active scan wait after the bounded timeout; no retry loop is created. */
    synchronized int timeout(long nowMs) {
        if (active == null) return RESULT_NONE;
        completeActive(RESULT_TIMEOUT, resultGeneration, false, nowMs);
        return RESULT_TIMEOUT;
    }

    /** The platform call failed or threw; stop waiting without publishing anything. */
    synchronized void cancelRequest() {
        if (active != null) completeActive(RESULT_CANCELLED, resultGeneration, false, -1L);
    }

    synchronized int cancelRequest(long nowMs, int status) {
        if (active == null) return RESULT_NONE;
        completeActive(status, resultGeneration, false, nowMs);
        return status;
    }

    /**
     * Permission revoked: cancel every pending request, discard fresh-cache reuse and
     * advance the generation so a stale read/table cannot be published afterwards.
     */
    synchronized int invalidateForPermission(long nowMs) {
        if (active != null) completeActive(RESULT_CANCELLED, resultGeneration, false, nowMs);
        lastResultTimestampMs = -1L;
        lastFreshAtMs = -1L;
        lastFreshHadResults = false;
        lastFreshSource = SOURCE_NONE;
        lastFreshRequestId = -1L;
        // A future grant must allow an immediate explicit user tap, not inherit a
        // cooldown, guard or budget consumed while scanning was unavailable.
        lastUserRequestAtMs = Long.MIN_VALUE;
        lastGuestDispatchAtMs = Long.MIN_VALUE;
        foregroundGuardUntilMs = Long.MIN_VALUE;
        lastUserFailureAtMs = Long.MIN_VALUE;
        lastUserFailureRequestId = -1L;
        lastUserFailureRetryAttempt = 0;
        dispatchTimes.clear();
        backgroundDispatchTimes.clear();
        resultGeneration++;
        return resultGeneration;
    }

    /** Releases foreground reservation when the Connectivity activity is not visible. */
    synchronized void setForegroundVisible(boolean visible) {
        if (!visible) foregroundGuardUntilMs = Long.MIN_VALUE;
    }

    /** WifiLink shutdown: cancel the active task and advance generation for late callbacks. */
    synchronized int shutdown(long nowMs) {
        if (active != null) completeActive(RESULT_CANCELLED, resultGeneration, false, nowMs);
        lastFreshAtMs = -1L;
        lastFreshHadResults = false;
        lastFreshSource = SOURCE_NONE;
        lastFreshRequestId = -1L;
        foregroundGuardUntilMs = Long.MIN_VALUE;
        lastUserRequestAtMs = Long.MIN_VALUE;
        lastGuestDispatchAtMs = Long.MIN_VALUE;
        lastUserFailureAtMs = Long.MIN_VALUE;
        lastUserFailureRequestId = -1L;
        lastUserFailureRetryAttempt = 0;
        dispatchTimes.clear();
        backgroundDispatchTimes.clear();
        resultGeneration++;
        return resultGeneration;
    }

    /**
     * Serialises table publication by generation. Generation 0 is the startup cached
     * baseline and may publish only before any fresh generation. A newer generation always
     * wins; an older/late publication is rejected.
     */
    synchronized boolean acceptPublication(int generation) {
        if (generation < 0) return false;
        if (generation == 0) return publishedGeneration == 0;
        if (generation <= publishedGeneration) return false;
        publishedGeneration = generation;
        return true;
    }

    synchronized int publishedGeneration() {
        return publishedGeneration;
    }

    static String sourceName(int source) {
        switch (source) {
            case SOURCE_GUEST_BACKGROUND: return "guest_background";
            case SOURCE_USER_FOREGROUND: return "user_foreground";
            case FRESH_SOURCE_EXTERNAL: return "external_broadcast";
            default: return "none";
        }
    }

    static String decisionName(int decision) {
        switch (decision) {
            case DECISION_START: return "start";
            case DECISION_COALESCE: return "coalesce";
            case DECISION_REUSE_CACHE: return "reuse_cache";
            case DECISION_USER_THROTTLED: return "user_throttled";
            case DECISION_DEFER_BACKGROUND: return "defer_background";
            case DECISION_LOCAL_BUDGET_DEFERRED: return "local_budget_deferred";
            case DECISION_RETRY_EXHAUSTED: return "retry_exhausted";
            default: return "invalid";
        }
    }
}