// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: verifies Android network-type constants map to display labels offline.
package dev.idroid.panel;

public final class CellularSignalMappingTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) {
        check("5g".equals(CellularStatus.radioTechnology(CellularStatus.OVERRIDE_NR_NSA,
                CellularStatus.NETWORK_TYPE_LTE)), "NSA override reports 5g");
        check("5g".equals(CellularStatus.radioTechnology(CellularStatus.OVERRIDE_NR_ADVANCED,
                CellularStatus.NETWORK_TYPE_LTE)), "NR advanced override reports 5g");
        check("5g".equals(CellularStatus.radioTechnology(0, CellularStatus.NETWORK_TYPE_NR)), "NR");
        check("4g".equals(CellularStatus.radioTechnology(0, CellularStatus.NETWORK_TYPE_LTE)), "LTE");
        check("3g".equals(CellularStatus.radioTechnology(0, 15)), "HSPAP");
        check("2g".equals(CellularStatus.radioTechnology(0, 2)), "EDGE");
        check("unavailable".equals(CellularStatus.radioTechnology(0, 0)), "unknown network type");
        check("unknown".equals(CellularStatus.radioTechnology(0, 99)), "unmapped type not guessed");
        System.out.println("CellularSignalMappingTest: ok (MOCK)");
    }
}
