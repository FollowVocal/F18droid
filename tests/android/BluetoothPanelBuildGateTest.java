package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelBuildGateTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(BluetoothBuildProfileRules.hostAllowed("iPhone14,7", "24B156", "24.5.0"), "24B156 allowed");
        check(BluetoothBuildProfileRules.approvedForH4("iPhone14,7", "24B156", "24.5.0"), "24B156 approved for H4");
        check(!BluetoothBuildProfileRules.hostAllowed("iPhone14,7", "22G100", "24.6.0"), "22G100 Host off");
        check(BluetoothBuildProfileRules.valid("iPhone14,7", "22G100", "24.6.0"), "22G100 still valid profile");
        check(!BluetoothBuildProfileRules.approvedForH4("iPhone14,7", "22G100", "24.6.0"), "22G100 H4 false");
        check(BluetoothBuildProfileRules.failClosed("iPhone14,7", "24B156", "24.6.0"), "wrong Darwin fails closed");
        check(BluetoothBuildProfileRules.failClosed("iPhone14,7", "22G100", "24.5.0"), "wrong 22G100 Darwin fails closed");
        check(BluetoothBuildProfileRules.failClosed("iPhone15,2", "24B156", "24.5.0"), "wrong machine fails closed");
        check(BluetoothBuildProfileRules.failClosed(null, "24B156", "24.5.0"), "null machine fails closed");
        check(BluetoothBuildProfileRules.openAllowed("iPhone14,7", "24B156", "24.5.0", true, true, true), "open 24B156");
        check(!BluetoothBuildProfileRules.openAllowed("iPhone14,7", "24B156", "24.5.0", true, false, true), "focus required");
        check(!BluetoothBuildProfileRules.openAllowed("iPhone14,7", "24B156", "24.5.0", true, true, false), "permission required");
        String profile = read("app/src/dev/idroid/panel/BluetoothBuildProfile.java");
        check(profile.contains("MACHINE.equals(machine)"), "machine alone never matches");
        check(profile.contains("BUILD_24B156.equals(build) && DARWIN_24B156.equals(darwin)"), "joint tuple 24B156");
        check(profile.contains("BUILD_22G100.equals(build) && DARWIN_22G100.equals(darwin)"), "joint tuple 22G100");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        int open = link.indexOf("static BluetoothLink open(");
        int gate = link.indexOf("BluetoothBuildProfile.hostAllowed(c)", open);
        int ctor = link.indexOf("new BluetoothLink(c", open);
        check(gate > open && ctor > gate, "gate runs before bind/constructor");
        String kernel = read("app/src/dev/idroid/panel/Kernel.java");
        int socket = kernel.indexOf("--bluetooth-socket");
        int hostGate = kernel.indexOf("BluetoothBuildProfile.hostAllowed(c)", kernel.indexOf("boolean hostDevice"));
        check(socket > 0 && hostGate > 0 && hostGate < socket, "kernel arg guarded by Build Gate");
        check(!kernel.contains("BT_HCI_TRANSPORT"), "no BT_HCI_TRANSPORT injection");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        int bAction = power.indexOf("Installer.quickAction(activity, (byte)'B')");
        int bGate = power.indexOf("BluetoothBuildProfile.hostAllowed(activity)", power.indexOf("private void off()"));
        check(bGate > 0 && bAction > bGate, "installer B guarded by Build Gate");
        System.out.println("BluetoothPanelBuildGateTest: ok (MOCK)");
    }
}
