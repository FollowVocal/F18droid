// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/**
 * R117.1.4 experimental transport shutdown controller. The real hardware path is
 * not compiled or opened in this build; only an offline mock state can be exercised
 * by unit tests. Shutdown never retries or restarts automatically.
 */
final class TransportShutdownController {
    private final boolean mockBackendForTest;
    private boolean endpointOpen;
    private boolean workerRunning;
    private boolean autoRetry;
    private int retryCount;
    private int restartCount;
    private String state = "closed";
    private String stopReason = "";

    TransportShutdownController() { this(false); }

    TransportShutdownController(boolean mockBackendForTest) {
        this.mockBackendForTest = mockBackendForTest;
    }

    synchronized boolean connect(ExperimentalBluetoothGate gate, long generation,
                                 long currentGeneration) {
        if (!mockBackendForTest) {
            state = "closed_hardware_path_unavailable";
            endpointOpen = false;
            workerRunning = false;
            return false;
        }
        if (gate == null || !gate.experimentalH4Allowed() || gate.authorizedGeneration() != generation
                || generation != currentGeneration) {
            state = "closed_gate_denied";
            endpointOpen = false;
            workerRunning = false;
            return false;
        }
        endpointOpen = true;
        workerRunning = true;
        state = "mock_open";
        return true;
    }

    synchronized void shutdown(String reason) {
        endpointOpen = false;
        workerRunning = false;
        autoRetry = false;
        state = "closed";
        stopReason = reason == null ? "unspecified" : reason;
    }

    synchronized boolean endpointOpen() { return endpointOpen; }
    synchronized boolean workerRunning() { return workerRunning; }
    synchronized boolean autoRetry() { return autoRetry; }
    synchronized int retryCount() { return retryCount; }
    synchronized int restartCount() { return restartCount; }
    synchronized String state() { return state; }
    synchronized String stopReason() { return stopReason; }
}