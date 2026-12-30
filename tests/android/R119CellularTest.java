// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: R119 cellular mapping, stale-field clearing and wire metadata; no radio access.
package dev.idroid.panel;

public final class R119CellularTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) {
        // Pulling the SIM while an old in-service callback still carries carrier/signal/5G.
        String stale = CellularStatus.snapshot(CellularStatus.SIM_ABSENT,
                CellularStatus.STATE_OUT_OF_SERVICE, CellularStatus.NETWORK_TYPE_NR,
                CellularStatus.OVERRIDE_NR_ADVANCED, 4, true, "OldCarrier", "wifi", true,
                "none", 0);
        check(stale.contains("sim=absent"), "absent SIM");
        check(stale.contains("service=out_of_service"), "service stays known");
        check(stale.contains("available=true"), "absent SIM is a known snapshot");
        check(stale.contains("operator=unavailable"), "stale operator cleared");
        check(stale.contains("signal=unavailable"), "stale signal cleared");
        check(stale.contains("rat=unavailable"), "stale 5G cleared");
        check(stale.contains("roaming=unavailable"), "stale roaming cleared");
        check(stale.contains("transport=wifi"), "active Wi-Fi transport kept independently");
        check(stale.contains("internet=up"), "Wi-Fi internet remains up without SIM");

        String noSelection = CellularStatus.snapshot(CellularStatus.SIM_READY,
                CellularStatus.STATE_IN_SERVICE, CellularStatus.NETWORK_TYPE_LTE, 0, 2,
                false, "Carrier", "cellular", true, "none", 0);
        check(noSelection.contains("operator=unavailable"), "no active subscription clears operator");
        check(noSelection.contains("signal=unavailable"), "no active subscription clears signal");

        // eSIM-only is represented by Android as one active subscription; status shape is identical.
        String esim = CellularStatus.snapshot(CellularStatus.SIM_READY,
                CellularStatus.STATE_IN_SERVICE, CellularStatus.NETWORK_TYPE_LTE, 0, 2,
                false, "Carrier", "cellular", true, "single", 1);
        check(esim.contains("sim_selection=single"), "eSIM-only selection");
        check(esim.contains("internet=up"), "internet on");
        check(esim.contains("operator=Carrier"), "operator kept");

        String stamped = CellularStatus.stamp(esim, 1798412345678L, 42L);
        check(stamped.contains("updated_ms=1798412345678"), "timestamp present");
        check(stamped.contains("sequence=42"), "sequence present");
        System.out.println("R119CellularTest: ok (MOCK)");
    }
}
