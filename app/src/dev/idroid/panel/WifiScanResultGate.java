// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure state gate for Wi-Fi scan freshness and local request throttling (R117.1.2.1).
 *
 * WifiManager.startScan() returning true only means Android accepted the request; it
 * does not prove getScanResults() contains new data. A result is published as fresh
 * only after SCAN_RESULTS_AVAILABLE_ACTION reports resultsUpdated=true and, when the
 * table is non-empty, its newest ScanResult.timestamp is newer than the baseline.
 * Cached tables and throttled broadcasts are never presented as a new scan.
 *
 * No Android imports: offline tests exercise every transition.
 */
final class WifiScanResultGate {
    static final long DEFAULT_MIN_INTERVAL_MS = 10_000L;

    static final int RESULT_NONE = 0;
    static final int RESULT_FRESH = 1;
    static final int RESULT_EMPTY_FRESH = 2;
    static final int RESULT_CACHE = 3;
    static final int RESULT_THROTTLED = 4;

    private final long minIntervalMs;
    private long lastRequestAtMs = Long.MIN_VALUE;
    private long lastResultTimestampMs = -1L;
    private boolean awaitingFresh;

    WifiScanResultGate() {
        this(DEFAULT_MIN_INTERVAL_MS);
    }

    WifiScanResultGate(long minIntervalMs) {
        this.minIntervalMs = Math.max(0L, minIntervalMs);
    }

    synchronized boolean withinThrottle(long nowMs) {
        return lastRequestAtMs != Long.MIN_VALUE
                && nowMs - lastRequestAtMs < minIntervalMs;
    }

    /** Starts a user/Guest scan request; false means the local cooldown is active. */
    synchronized boolean beginRequest(long nowMs) {
        if (withinThrottle(nowMs)) return false;
        lastRequestAtMs = nowMs;
        awaitingFresh = true;
        return true;
    }

    /** The platform call failed or threw; stop waiting without publishing anything. */
    synchronized void cancelRequest() {
        awaitingFresh = false;
    }

    synchronized boolean awaitingFresh() {
        return awaitingFresh;
    }

    synchronized long lastResultTimestampMs() {
        return lastResultTimestampMs;
    }

    /** Records the timestamp of the initial cached table without calling it fresh. */
    synchronized void noteBaseline(long newestTimestampMs) {
        if (newestTimestampMs > lastResultTimestampMs) {
            lastResultTimestampMs = newestTimestampMs;
        }
    }

    /**
     * Handles SCAN_RESULTS_AVAILABLE_ACTION. resultsUpdated is Android's
     * WifiManager.EXTRA_RESULTS_UPDATED. hasResults refers to the filtered table and
     * newestTimestampMs is its greatest ScanResult.timestamp (or -1 when empty).
     */
    synchronized int acceptBroadcast(long nowMs, boolean resultsUpdated,
                                     boolean hasResults, long newestTimestampMs) {
        boolean expecting = awaitingFresh;
        awaitingFresh = false;
        if (!resultsUpdated) return expecting ? RESULT_THROTTLED : RESULT_NONE;
        if (hasResults) {
            if (newestTimestampMs <= lastResultTimestampMs) return RESULT_CACHE;
            lastResultTimestampMs = newestTimestampMs;
            return RESULT_FRESH;
        }
        // An empty table is valid only in response to a scan the system says it updated.
        if (expecting) return RESULT_EMPTY_FRESH;
        return RESULT_NONE;
    }
}