// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** R117.1.4H offline panel/profile tests; no Android framework required. */
public final class R11714HTests {
    private static int failures;

    private static void check(String name, boolean ok, String detail) {
        System.out.println("TEST " + name + " " + (ok ? "PASS" : "FAIL") + " " + detail);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        boolean ok = true;
        BluetoothPanelState s = new BluetoothPanelState();
        ok &= s.state() == BluetoothPanelState.State.DISABLED;
        ok &= !s.markControllerReady(true);             // cannot skip transport
        ok &= s.state() == BluetoothPanelState.State.DISABLED;
        ok &= s.openTransport(true);
        ok &= s.state() == BluetoothPanelState.State.TRANSPORT_READY;
        ok &= !s.markHciReady(true);                    // cannot skip controller
        ok &= s.state() == BluetoothPanelState.State.TRANSPORT_READY;
        ok &= s.markControllerReady(true);
        ok &= s.state() == BluetoothPanelState.State.CONTROLLER_READY;
        ok &= s.markHciReady(true);
        ok &= s.state() == BluetoothPanelState.State.HCI_READY;
        s.fail("controller_lost");
        ok &= s.state() == BluetoothPanelState.State.FAILED;
        s.close();
        ok &= s.state() == BluetoothPanelState.State.DISABLED;
        // Failure evidence is required; missing evidence must land in FAILED.
        BluetoothPanelState s2 = new BluetoothPanelState();
        ok &= !s2.openTransport(false) && s2.state() == BluetoothPanelState.State.FAILED;
        BluetoothPanelState s3 = new BluetoothPanelState();
        ok &= s3.openTransport(true) && !s3.markControllerReady(false)
                && s3.state() == BluetoothPanelState.State.FAILED;
        check("BluetoothPanelStateTest", ok,
                "STATIC_VERIFIED DISABLED->TRANSPORT_READY->CONTROLLER_READY->HCI_READY separated; FAILED on missing evidence");

        boolean profileOk = true;
        profileOk &= !BluetoothBuildProfileRules.hostAllowed("iPhone14,7", "22G100", "24.6.0");
        profileOk &= !BluetoothBuildProfileRules.kernelSocketArgumentAllowed("iPhone14,7", "22G100", "24.6.0");
        profileOk &= BluetoothBuildProfileRules.hostAllowed("iPhone14,7", "24B156", "24.5.0");
        // Existing minimal discovery protocol remains closed for non-'P' frames.
        profileOk &= BluetoothLinkProtocol.classify(new byte[]{'P'}, 1) == BluetoothLinkProtocol.POWER_NOTICE;
        profileOk &= BluetoothLinkProtocol.classify(new byte[]{'H', '4'}, 2) == BluetoothLinkProtocol.UNSUPPORTED;
        // 22G100 Host path remains fail-closed -> panel must stay DISABLED.
        BluetoothPanelState current = new BluetoothPanelState();
        boolean closed = !BluetoothBuildProfileRules.hostAllowed("iPhone14,7", "22G100", "24.6.0");
        if (closed) current.close();
        profileOk &= current.state() == BluetoothPanelState.State.DISABLED;
        check("BluetoothPanel22G100ClosedTest", profileOk,
                "STATIC_VERIFIED 22G100 Host/H4 gate closed; panel DISABLED, not misleading READY");

        System.out.println("SUMMARY java_r11714h failures=" + failures);
        if (failures != 0) System.exit(1);
    }
}