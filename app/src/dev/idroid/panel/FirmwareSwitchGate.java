// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** Arbitrates device switching and firmware work in the app process. */
final class FirmwareSwitchGate {
    private long nextTicket;
    private long firmwareTicket;
    private boolean firmwareStarted;
    private boolean switching;

    synchronized long reserveFirmware() {
        if (switching || firmwareTicket != 0) return 0;
        firmwareTicket = ++nextTicket;
        return firmwareTicket;
    }

    synchronized boolean beginFirmware(long ticket) {
        if (ticket == 0 || ticket != firmwareTicket || firmwareStarted) return false;
        firmwareStarted = true;
        return true;
    }

    synchronized void finishFirmware(long ticket) {
        if (ticket != firmwareTicket) return;
        firmwareStarted = false;
        firmwareTicket = 0;
    }

    synchronized boolean firmwareBusy() {
        return firmwareTicket != 0;
    }

    synchronized boolean beginSwitch() {
        if (switching || firmwareTicket != 0) return false;
        switching = true;
        return true;
    }

    synchronized void endSwitch() {
        switching = false;
    }
}
