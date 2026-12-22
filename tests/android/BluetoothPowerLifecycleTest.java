// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline focus/lifecycle and source-contract test.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothPowerLifecycleTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) throws Exception {
        BluetoothPowerState s = new BluetoothPowerState();
        check(!s.canOpenLink(), "background cannot open link");
        s.focus(true);
        check(s.canOpenLink(), "foreground can open link");
        s.linkOpened();
        check(!s.canOpenLink(), "single link");
        s.setPending(BluetoothPowerState.WAIT_FOCUS);
        check(!s.canOpenLink(), "pending blocks new link");
        s.setPending(BluetoothPowerState.NONE);
        s.focus(false);
        check(!s.canOpenLink(), "lost focus blocks new link");
        s.linkClosed();
        s.focus(true);
        check(s.canOpenLink(), "restart after close");
        String power = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/BluetoothPower.java")), StandardCharsets.UTF_8);
        check(power.contains("boundGeneration != Kernel.generation()"), "generation cleanup");
        check(power.contains("unregisterReceiver(stateReceiver)"), "receiver released");
        check(power.contains("closeLink()"), "link closed on stop/focus loss");
        String act = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/MainActivity.java")), StandardCharsets.UTF_8);
        check(act.contains("bluetooth.focus(hasWindowFocus() && !isInPictureInPictureMode())"), "onResume");
        check(act.contains("bluetooth.focus(false)"), "onPause/onStop");
        check(act.contains("bluetooth.focus(resumed && hasFocus && !isInPictureInPictureMode())"), "focus");
        check(act.contains("bluetooth.focus(resumed && hasWindowFocus() && !small)"), "PiP");
        check(act.contains("onUserInteraction") && act.contains("bluetooth.input()"), "user input");
        check(act.contains("BluetoothPower.PERMISSION") && act.contains("BluetoothPower.ENABLE"), "results");
        check(act.contains("bluetooth.stop();"), "onStop stops Host service");
        System.out.println("BluetoothPowerLifecycleTest: ok (MOCK)");
    }
}
