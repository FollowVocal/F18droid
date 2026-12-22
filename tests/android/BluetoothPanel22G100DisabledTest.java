package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanel22G100DisabledTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        String m = "iPhone14,7", b = "22G100", d = "24.6.0";
        check(BluetoothBuildProfileRules.classify(m, b, d) == BluetoothBuildProfileRules.Build.BUILD_22G100,
                "22G100 recognized");
        check(!BluetoothBuildProfileRules.hostAllowed(m, b, d), "Host disabled");
        check(!BluetoothBuildProfileRules.approvedForH4(m, b, d), "approved_for_h4 false");
        check(!BluetoothBuildProfileRules.openAllowed(m, b, d, true, true, true), "open returns null");
        check(!BluetoothBuildProfileRules.installerBActionAllowed(m, b, d), "installer B disabled");
        check(!BluetoothBuildProfileRules.kernelSocketArgumentAllowed(m, b, d), "bluetooth-socket argument disabled");
        check(BluetoothBuildProfileRules.approvedForH4(m, "24B156", "24.5.0"), "24B156 path still allowed in table");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("if (!supported(c) || !BluetoothBuildProfile.hostAllowed(c)) return null;"),
                "open null before binding discovery.sock");
        int pathCall = link.indexOf("File path = path(activity);");
        int gateIndex = link.indexOf("BluetoothBuildProfile.hostAllowed(c)");
        check(gateIndex > 0 && pathCall > gateIndex, "no socket path/bind before gate");
        int bind = link.indexOf("bound.bind(");
        check(bind > pathCall, "bind occurs only inside gated constructor");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.indexOf("BluetoothBuildProfile.hostAllowed(activity)") < power.indexOf("Installer.quickAction"),
                "22G100 cannot send installer B");
        String kernel = read("app/src/dev/idroid/panel/Kernel.java");
        int hostDevice = kernel.indexOf("boolean hostDevice");
        String gateSnippet = kernel.substring(hostDevice, Math.min(kernel.length(), hostDevice + 260));
        check(gateSnippet.contains("BluetoothBuildProfile.hostAllowed(c)"), "Kernel arg double-gated");
        String profile = read("app/src/dev/idroid/panel/BluetoothBuildProfile.java");
        check(profile.contains("vendorPending"), "22G100 vendor remains pending marker");
        check(profile.indexOf("new BluetoothBuildProfile(machine, build, darwin, BuildId.BUILD_22G100") > 0,
                "22G100 construction exists but unapproved");
        System.out.println("BluetoothPanel22G100DisabledTest: ok (MOCK)");
    }
}
