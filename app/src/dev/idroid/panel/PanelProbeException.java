// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * A device switch refused before the old guest was stopped because the panel probe did not
 * produce a result that allows switching. The typed result travels through
 * DeviceSwitchCoordinator to SettingsActivity so the user gets a specific message.
 */
final class PanelProbeException extends Exception {
    final PanelProbeResult result;

    PanelProbeException(PanelProbeResult result) {
        super("panel probe failed: " + (result == null ? PanelProbeResult.IO_ERROR.name() : result.name()));
        this.result = result == null ? PanelProbeResult.IO_ERROR : result;
    }
}