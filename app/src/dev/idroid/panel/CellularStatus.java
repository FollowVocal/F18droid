// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure mapping for the host cellular snapshot. No Android imports so it is covered by
 * offline tests. Values that Android cannot provide (permission denied, unknown radio,
 * absent SIM) are published as "unavailable" rather than guessed.
 */
final class CellularStatus {
    // Values mirror android.telephony.TelephonyManager / ServiceState / TelephonyDisplayInfo.
    static final int SIM_ABSENT = 1;
    static final int SIM_READY = 5;
    static final int STATE_IN_SERVICE = 0;
    static final int STATE_OUT_OF_SERVICE = 1;
    static final int STATE_EMERGENCY_ONLY = 2;
    static final int STATE_POWER_OFF = 3;
    static final int NETWORK_TYPE_LTE = 13;
    static final int NETWORK_TYPE_NR = 20;
    static final int OVERRIDE_NR_NSA = 3;
    static final int OVERRIDE_NR_ADVANCED = 5;

    private CellularStatus() { }

    static String unavailable(String permission) {
        return "version=1\n"
                + "available=false\n"
                + "permission=" + clean(permission, "unknown") + "\n"
                + "sim=unavailable\n"
                + "service=unavailable\n"
                + "rat=unavailable\n"
                + "signal=unavailable\n"
                + "roaming=unavailable\n"
                + "operator=unavailable\n"
                + "transport=unavailable\n"
                + "internet=unavailable\n";
    }

    /** R117.1.1: explicit SIM selection metadata (never silently chooses a slot). */
    static String unavailable(String permission, String selection, int slots) {
        return unavailable(permission).replace("permission=" + clean(permission, "unknown") + "\n",
                "permission=" + clean(permission, "unknown") + "\n"
                        + "sim_selection=" + clean(selection, "unknown") + "\n"
                        + "sim_slots=" + (slots >= 0 ? Integer.toString(slots) : "unknown") + "\n");
    }

    static String snapshot(int simState, int serviceState, int networkType, int overrideNetworkType,
                           int signalLevel, boolean roaming, String operator, String transport,
                           boolean internetUp) {
        return snapshot(simState, serviceState, networkType, overrideNetworkType, signalLevel,
                roaming, operator, transport, internetUp, null, -1);
    }

    /**
     * @param selection {@code null} for the original R117.1 key set, otherwise
     *     none/single/default_data/ambiguous/unknown; ambiguous keeps fields unavailable.
     */
    static String snapshot(int simState, int serviceState, int networkType, int overrideNetworkType,
                           int signalLevel, boolean roaming, String operator, String transport,
                           boolean internetUp, String selection, int slots) {
        String sim;
        switch (simState) {
            case SIM_READY: sim = "ready"; break;
            case SIM_ABSENT: sim = "absent"; break;
            case 2: case 3: case 4: case 6: sim = "locked"; break;
            default: sim = "unavailable"; break;
        }
        String service;
        switch (serviceState) {
            case STATE_IN_SERVICE: service = "in_service"; break;
            case STATE_OUT_OF_SERVICE: service = "out_of_service"; break;
            case STATE_EMERGENCY_ONLY: service = "emergency_only"; break;
            case STATE_POWER_OFF: service = "power_off"; break;
            default: service = "unavailable"; break;
        }
        boolean ambiguous = "ambiguous".equals(selection);
        // R119: a device with no SIM / no active subscription must never keep a stale
        // operator, signal bars or radio label from an earlier callback.
        boolean cleared = ambiguous || simState == SIM_ABSENT || "none".equals(selection);
        String rat = cleared ? "unavailable" : radioTechnology(overrideNetworkType, networkType);
        String signal = !cleared && signalLevel >= 0 && signalLevel <= 4
                ? Integer.toString(signalLevel) : "unavailable";
        boolean serviceKnown = !cleared && serviceState >= 0 && serviceState <= 3;
        boolean hasOperator = !cleared && operator != null && !operator.trim().isEmpty();
        StringBuilder out = new StringBuilder();
        out.append("version=1\n")
                .append("available=").append(ambiguous ? "false" : (serviceState >= 0 && serviceState <= 3 ? "true" : "false")).append('\n')
                .append("permission=granted\n");
        if (selection != null) {
            out.append("sim_selection=").append(clean(selection, "unknown")).append('\n')
                    .append("sim_slots=").append(slots >= 0 ? Integer.toString(slots) : "unknown").append('\n');
        }
        out.append("sim=").append(ambiguous ? "unavailable" : sim).append('\n')
                .append("service=").append(cleared && simState != SIM_ABSENT ? "unavailable"
                        : (ambiguous ? "unavailable" : service)).append('\n')
                .append("rat=").append(rat).append('\n')
                .append("signal=").append(signal).append('\n')
                .append("roaming=").append(serviceKnown ? (roaming ? "true" : "false") : "unavailable").append('\n')
                .append("operator=").append(hasOperator ? clean(operator.trim(), "unavailable") : "unavailable").append('\n')
                .append("transport=").append(clean(transport, "unavailable")).append('\n')
                .append("internet=").append(internetUp ? "up" : "down").append('\n');
        return out.toString();
    }

    /** R119: append a host timestamp and monotonic sequence to the wire snapshot. */
    static String stamp(String snapshot, long updatedMs, long sequence) {
        return snapshot + "updated_ms=" + Math.max(0L, updatedMs) + "\n"
                + "sequence=" + Math.max(0L, sequence) + "\n";
    }

    /** Android's display override can say 5G where the raw data type still reports LTE. */
    static String radioTechnology(int overrideNetworkType, int networkType) {
        if (overrideNetworkType == OVERRIDE_NR_NSA || overrideNetworkType == OVERRIDE_NR_ADVANCED)
            return "5g";
        if (networkType == NETWORK_TYPE_NR) return "5g";
        if (networkType == NETWORK_TYPE_LTE) return "4g";
        switch (networkType) {
            case 3:   // UMTS
            case 8:   // HSDPA
            case 9:   // HSUPA
            case 10:  // HSPA
            case 15:  // HSPAP
                return "3g";
            case 1:   // GPRS
            case 2:   // EDGE
            case 16:  // GSM
                return "2g";
            case 0:   // UNKNOWN
            case -1:
                return "unavailable";
            default:
                return "unknown";
        }
    }

    static String clean(String value, String fallback) {
        if (value == null) return fallback;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length() && out.length() < 64; i++) {
            char c = value.charAt(i);
            if (c >= 0x20 && c != 0x7f && c != '\n' && c != '\r' && c != '=') out.append(c);
        }
        String s = out.toString().trim();
        return s.isEmpty() ? fallback : s;
    }
}