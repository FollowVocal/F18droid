// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline mapping test; no telephony hardware or SIM is accessed.
package dev.idroid.panel;

public final class CellularNetworkStateTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) {
        String denied = CellularStatus.unavailable("denied");
        check(denied.contains("available=false"), "denied available=false");
        check(denied.contains("service=unavailable"), "denied service unavailable");
        check(denied.contains("operator=unavailable"), "denied operator unavailable");
        check(denied.contains("transport=unavailable"), "denied transport unavailable");

        String absent = CellularStatus.snapshot(CellularStatus.SIM_ABSENT,
                CellularStatus.STATE_OUT_OF_SERVICE, 0, 0, -1, false, null, "none", false);
        check(absent.contains("available=true"), "no sim service state known");
        check(absent.contains("sim=absent"), "no sim");
        check(absent.contains("service=out_of_service"), "no service");
        check(absent.contains("signal=unavailable"), "unknown signal");
        check(absent.contains("operator=unavailable"), "missing operator not faked");
        check(absent.contains("internet=down"), "internet down");

        String inService = CellularStatus.snapshot(CellularStatus.SIM_READY,
                CellularStatus.STATE_IN_SERVICE, CellularStatus.NETWORK_TYPE_LTE, 0, 3,
                true, "Carrier\nInjected", "cellular", true);
        check(inService.contains("sim=ready"), "sim ready");
        check(inService.contains("service=in_service"), "in service");
        check(inService.contains("roaming=true"), "roaming");
        check(inService.contains("operator=CarrierInjected"), "operator sanitized");
        check(inService.contains("transport=cellular"), "transport");
        check(inService.contains("internet=up"), "internet up");

        String emergency = CellularStatus.snapshot(CellularStatus.SIM_READY,
                CellularStatus.STATE_EMERGENCY_ONLY, 0, 0, 0, false, "", "none", false);
        check(emergency.contains("service=emergency_only"), "emergency only");
        System.out.println("CellularNetworkStateTest: ok (MOCK)");
    }
}
