// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Outcome of one bounded panel liveness probe (R118-C-FIX-03).
 *
 * <p>The result is deliberately explicit instead of a boolean: an unresponsive panel, a
 * malformed response and a closed listener must never be collapsed into "the old panel is
 * gone", because a device switch may only proceed after a healthy {@link #RESPONDED} or a
 * clean, protocol-valid {@link #PEER_DISCONNECTED}.
 */
enum PanelProbeResult {
    /** The panel answered with a complete, valid little-endian power header. */
    RESPONDED,
    /** The peer accepted the connection and closed it cleanly before sending any bytes. */
    PEER_DISCONNECTED,
    /** The TCP connect or the header read exceeded its bounded timeout. */
    TIMEOUT,
    /** Bad magic, invalid fields, an incomplete header or a read error after partial bytes. */
    PROTOCOL_ERROR,
    /** Nothing is listening on the panel port (connection refused, or no valid port). */
    CONNECTION_REFUSED,
    /** Any other transport error before the peer sent a protocol response. */
    IO_ERROR,
    /** The caller cancelled the probe (user action or Activity lifecycle). */
    CANCELLED;

    /** Only these two results allow a device switch to stop the old guest and persist. */
    boolean allowsDeviceSwitch() {
        return this == RESPONDED || this == PEER_DISCONNECTED;
    }
}