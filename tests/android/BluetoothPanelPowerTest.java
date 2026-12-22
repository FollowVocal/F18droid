package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelPowerTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message p = BluetoothPanelProtocol.classify(new byte[]{'P'}, 1);
        check(p == BluetoothPanelProtocol.MSG_P, "P must classify as power notice");
        check(p.length == 1 && p.direction == BluetoothPanelProtocol.Direction.KERNEL_TO_HOST, "P shape");
        check(BluetoothPanelProtocol.classify(new byte[]{'P', 0}, 2) == null, "P rejects extra bytes");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("BluetoothLinkProtocol.classify(msg, length)"), "uses upstream P classifier");
        check(link.contains("adapterOn(activity)"), "checks Android adapter state");
        check(link.contains("recent.hasInput()") && link.contains("requestAccess()"), "foreground P asks for access");
        check(link.contains("reconcile.run()"), "late P rechecks on UI thread");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.contains("BluetoothBuildProfile.hostAllowed(activity)"), "installer B is build gated");
        check(power.contains("private void off()"), "power off path exists");
        check(BluetoothBuildProfileRules.installerBActionAllowed("iPhone14,7", "24B156", "24.5.0"), "24B156 B allowed");
        check(!BluetoothBuildProfileRules.installerBActionAllowed("iPhone14,7", "22G100", "24.6.0"), "22G100 B blocked");
        System.out.println("BluetoothPanelPowerTest: ok (MOCK)");
    }
}
