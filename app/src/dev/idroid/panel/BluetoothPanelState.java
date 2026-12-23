// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * R117.1.4H Bluetooth panel state machine.
 *
 * A panel state must never advance just because a socket or transport opened:
 * DISABLED -> TRANSPORT_READY -> CONTROLLER_READY -> HCI_READY are separate
 * evidence transitions, and any failure lands in FAILED. This class is pure
 * Java so it can be exercised offline without Android or a controller.
 */
final class BluetoothPanelState {
    enum State { DISABLED, TRANSPORT_READY, CONTROLLER_READY, HCI_READY, FAILED }

    private State state = State.DISABLED;
    private String reason = "initial";

    State state() { return state; }
    String reason() { return reason; }

    boolean openTransport(boolean opened) {
        if (state != State.DISABLED) return false;
        if (!opened) {
            state = State.FAILED;
            reason = "transport_open_failed";
            return false;
        }
        state = State.TRANSPORT_READY;
        reason = "transport_open_only_not_controller_ready";
        return true;
    }

    boolean markControllerReady(boolean evidence) {
        if (state != State.TRANSPORT_READY || !evidence) {
            if (state == State.TRANSPORT_READY && !evidence) {
                state = State.FAILED;
                reason = "controller_ready_without_evidence";
            }
            return false;
        }
        state = State.CONTROLLER_READY;
        reason = "controller_verified";
        return true;
    }

    boolean markHciReady(boolean evidence) {
        if (state != State.CONTROLLER_READY || !evidence) {
            if (state == State.CONTROLLER_READY && !evidence) {
                state = State.FAILED;
                reason = "hci_ready_without_evidence";
            }
            return false;
        }
        state = State.HCI_READY;
        reason = "hci_verified";
        return true;
    }

    void fail(String why) {
        state = State.FAILED;
        reason = (why == null || why.isEmpty()) ? "failed" : why;
    }

    void close() {
        state = State.DISABLED;
        reason = "closed";
    }
}