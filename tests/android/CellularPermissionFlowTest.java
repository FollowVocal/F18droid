// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline cellular permission/selection mapping; no TelephonyManager or SIM is accessed.
package dev.idroid.panel;

public final class CellularPermissionFlowTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        String denied = CellularStatus.unavailable("denied");
        check(denied.contains("permission=denied"), "denial recorded");
        check(denied.contains("available=false"), "denied unavailable");
        check(denied.contains("sim=unavailable"), "denied SIM unavailable");
        check(denied.contains("operator=unavailable"), "denied operator unavailable");
        check(!denied.contains("\noperator=\n"), "no empty operator line");

        String deniedWithSelection = CellularStatus.unavailable("denied", "none", 0);
        check(deniedWithSelection.contains("sim_selection=none"), "selection metadata");
        check(deniedWithSelection.contains("sim_slots=0"), "slot metadata");

        String noSim = CellularStatus.snapshot(CellularStatus.SIM_ABSENT,
                CellularStatus.STATE_OUT_OF_SERVICE, 0, 0, 0, false, "", "none", false,
                "single", 1);
        check(noSim.contains("sim=absent"), "absent SIM");
        check(noSim.contains("service=out_of_service"), "no service");
        check(noSim.contains("operator=unavailable"), "absent SIM does not fake operator");
        check(noSim.contains("sim_selection=single"), "single selection");

        String dual = CellularStatus.snapshot(CellularStatus.SIM_READY,
                CellularStatus.STATE_IN_SERVICE, CellularStatus.NETWORK_TYPE_LTE, 0, 3,
                false, "Carrier", "cellular", true, "default_data", 2);
        check(dual.contains("sim_selection=default_data"), "default data subscription");
        check(dual.contains("sim_slots=2"), "two slots recorded");
        check(dual.contains("signal=3"), "signal");

        String ambiguous = CellularStatus.snapshot(CellularStatus.SIM_READY,
                CellularStatus.STATE_IN_SERVICE, CellularStatus.NETWORK_TYPE_LTE, 0, 4,
                true, "Carrier", "cellular", true, "ambiguous", 2);
        check(ambiguous.contains("sim_selection=ambiguous"), "ambiguous recorded");
        check(ambiguous.contains("available=false"), "ambiguous not usable");
        check(ambiguous.contains("sim=unavailable"), "ambiguous SIM hidden");
        check(ambiguous.contains("rat=unavailable"), "ambiguous RAT hidden");
        check(ambiguous.contains("signal=unavailable"), "ambiguous signal hidden");
        check(ambiguous.contains("operator=unavailable"), "ambiguous operator hidden");

        String legacy = CellularStatus.snapshot(CellularStatus.SIM_READY,
                CellularStatus.STATE_IN_SERVICE, CellularStatus.NETWORK_TYPE_LTE, 0, 3,
                true, "Carrier", "cellular", true);
        check(!legacy.contains("sim_selection"), "R117.1 key set preserved for legacy callers");
        System.out.println("CellularPermissionFlowTest: ok (MOCK)");
    }
}