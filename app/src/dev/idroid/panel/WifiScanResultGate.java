// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure state machine for Wi-Fi scan arbitration, freshness and local request throttling
 * (R117.1.2.1, extended in R117.1.2.2).
 *
 * Guest background scans and user foreground scans are tracked as distinct request
 * sources. Only the user foreground source owns the 10-second user cooldown, so the
 * guest's periodic scans cannot consume or push out the user's scan slot. At most one
 * Android scan task is active at a time: a request arriving during an active task is
 * coalesced onto it, and Guest background requests reuse sufficiently fresh real results
 * instead of repeatedly invoking WifiManager.startScan().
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
    static final long DEFAULT_MIN_INTERVAL_MS = 10_000L;
    static final long DEFAULT_USER_FRESH_REUSE_MS = 5_000L;
    static final long DEFAULT_GUEST_FRESH_REUSE_MS = 30_000L;
    static final long DEFAULT_GUEST_MIN_INTERVAL_MS = 10_000L;

    // Request sources.
    static final int SOURCE_NONE = 0;
    static final int SOURCE_GUEST_BACKGROUND = 1;
    static final int SOURCE_USER_FOREGROUND = 2;

    // Decisions returned by request(source, nowMs).
    static final int DECISION_START = 0;
    static final int DECISION_COALESCE = 1;
    static final int DECISION_REUSE_CACHE = 2;
    static final int DECISION_USER_THROTTLED = 3;
    static final int DECISION_DEFER_BACKGROUND = 4;
    static final int DECISION_INVALID = 5;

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

        RequestDecision(int decision, RequestRecord request, int generation, long cachedAtMs) {
            this.decision = decision;
            this.request = request;
            this.generation = generation;
            this.cachedAtMs = cachedAtMs;
        }
    }

    private final long minUserIntervalMs;
    private final long userFreshReuseMs;
    private final long guestFreshReuseMs;
    private final long guestMinIntervalMs;

    private long lastUserRequestAtMs = Long.MIN_VALUE;
    private long lastGuestDispatchAtMs = Long.MIN_VALUE;
    private long lastResultTimestampMs = -1L;
    private long lastFreshAtMs = -1L;
    private boolean lastFreshHadResults;
    private int resultGeneration;
    private int publishedGeneration;

    private RequestRecord active;
    private final List<RequestRecord> coalesced = new ArrayList<>();
    private final ArrayDeque<RequestRecord> history = new ArrayDeque<>();
    private long nextRequestId = 1L;

    WifiScanResultGate() {
        this(DEFAULT_MIN_INTERVAL_MS);
    }

    WifiScanResultGate(long minIntervalMs) {
        this(minIntervalMs, DEFAULT_USER_FRESH_REUSE_MS,
                DEFAULT_GUEST_FRESH_REUSE_MS, DEFAULT_GUEST_MIN_INTERVAL_MS);
    }

    WifiScanResultGate(long minUserIntervalMs, long userFreshReuseMs,
                       long guestFreshReuseMs, long guestMinIntervalMs) {
        this.minUserIntervalMs = Math.max(0L, minUserIntervalMs);
        this.userFreshReuseMs = Math.max(0L, userFreshReuseMs);
        this.guestFreshReuseMs = Math.max(0L, guestFreshReuseMs);
        this.guestMinIntervalMs = Math.max(0L, guestMinIntervalMs);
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
            return new RequestDecision(DECISION_INVALID, null, resultGeneration, -1L);
        }
        return requestLocked(source, nowMs);
    }

    private RequestDecision requestLocked(int source, long nowMs) {
        if (source == SOURCE_USER_FOREGROUND && withinUserThrottle(nowMs)) {
            // A rejected repeat does not move the cooldown timestamp.
            RequestRecord rejected = newRecord(source, nowMs);
            rejected.completionStatus = RESULT_LOCAL_THROTTLED;
            return new RequestDecision(DECISION_USER_THROTTLED, rejected, resultGeneration, -1L);
        }
        if (source == SOURCE_USER_FOREGROUND) lastUserRequestAtMs = nowMs;

        RequestRecord rec = newRecord(source, nowMs);

        // One Android scan task at a time. Both sources may wait on the same real result.
        if (active != null) {
            rec.coalesced = true;
            coalesced.add(rec);
            return new RequestDecision(DECISION_COALESCE, rec, resultGeneration,
                    active.cachedAtMs);
        }

        // Reuse a genuinely fresh real result instead of spending another Android scan.
        long reuseWindow = source == SOURCE_USER_FOREGROUND ? userFreshReuseMs : guestFreshReuseMs;
        if (lastFreshHadResults && lastFreshAtMs >= 0L) {
            long age = nowMs - lastFreshAtMs;
            if (age >= 0L && age <= reuseWindow) {
                rec.completionStatus = RESULT_CACHE_REUSED;
                rec.resultGeneration = resultGeneration;
                rec.cachedAtMs = lastFreshAtMs;
                return new RequestDecision(DECISION_REUSE_CACHE, rec, resultGeneration,
                        lastFreshAtMs);
            }
        }

        // Guest background must not hammer Android while its own attempt is in cooldown.
        if (source == SOURCE_GUEST_BACKGROUND && withinGuestMinInterval(nowMs)) {
            rec.completionStatus = RESULT_DEFERRED;
            return new RequestDecision(DECISION_DEFER_BACKGROUND, rec, resultGeneration, -1L);
        }

        active = rec;
        rec.active = true;
        rec.dispatchAtMs = nowMs;
        if (source == SOURCE_GUEST_BACKGROUND) lastGuestDispatchAtMs = nowMs;
        return new RequestDecision(DECISION_START, rec, resultGeneration, -1L);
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
            completeActive(RESULT_START_FAILED, resultGeneration, false);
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
     * newestTimestampMs is its greatest ScanResult.timestamp (or -1 when empty).
     * readGeneration was captured by beginRead() before getScanResults().
     */
    synchronized int acceptBroadcast(long nowMs, boolean resultsUpdated,
                                     boolean hasResults, long newestTimestampMs,
                                     int readGeneration) {
        RequestRecord activeRec = active;
        boolean expecting = activeRec != null;

        if (!resultsUpdated) {
            if (expecting) {
                completeActive(RESULT_SYSTEM_THROTTLED, resultGeneration, false);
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
                int generation = resultGeneration;
                if (expecting) completeActive(RESULT_FRESH, generation, true);
                return RESULT_FRESH;
            }
            if (expecting) completeActive(RESULT_CACHE, resultGeneration, false);
            return RESULT_CACHE;
        }

        if (!expecting) return RESULT_NONE;
        resultGeneration++;
        lastFreshAtMs = nowMs;
        lastFreshHadResults = false;
        int generation = resultGeneration;
        completeActive(RESULT_EMPTY_FRESH, generation, true);
        return RESULT_EMPTY_FRESH;
    }

    private void completeActive(int status, int generation, boolean setRequestGeneration) {
        RequestRecord finished = active;
        active = null;
        if (finished != null) {
            finished.active = false;
            finished.completionStatus = status;
            if (setRequestGeneration || finished.resultGeneration < 0) {
                finished.resultGeneration = generation;
            }
        }
        for (RequestRecord r : coalesced) {
            r.coalesced = false;
            r.completionStatus = status;
            if (setRequestGeneration || r.resultGeneration < 0) {
                r.resultGeneration = generation;
            }
        }
        coalesced.clear();
    }

    /** Ends an active scan wait after the bounded timeout; no retry loop is created. */
    synchronized int timeout(long nowMs) {
        if (active == null) return RESULT_NONE;
        completeActive(RESULT_TIMEOUT, resultGeneration, false);
        return RESULT_TIMEOUT;
    }

    /** The platform call failed or threw; stop waiting without publishing anything. */
    synchronized void cancelRequest() {
        if (active != null) completeActive(RESULT_CANCELLED, resultGeneration, false);
    }

    synchronized int cancelRequest(long nowMs, int status) {
        if (active == null) return RESULT_NONE;
        completeActive(status, resultGeneration, false);
        return status;
    }

    /**
     * Permission revoked: cancel every pending request, discard fresh-cache reuse and
     * advance the generation so a stale read/table cannot be published afterwards.
     */
    synchronized int invalidateForPermission(long nowMs) {
        if (active != null) completeActive(RESULT_CANCELLED, resultGeneration, false);
        lastResultTimestampMs = -1L;
        lastFreshAtMs = -1L;
        lastFreshHadResults = false;
        // A future grant must allow an immediate explicit user tap, not inherit a
        // cooldown consumed while scanning was unavailable.
        lastUserRequestAtMs = Long.MIN_VALUE;
        lastGuestDispatchAtMs = Long.MIN_VALUE;
        resultGeneration++;
        return resultGeneration;
    }

    /** WifiLink shutdown: cancel the active task and advance generation for late callbacks. */
    synchronized int shutdown(long nowMs) {
        if (active != null) completeActive(RESULT_CANCELLED, resultGeneration, false);
        lastFreshAtMs = -1L;
        lastFreshHadResults = false;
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
            default: return "invalid";
        }
    }
}