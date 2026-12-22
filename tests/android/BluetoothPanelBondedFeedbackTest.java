package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelBondedFeedbackTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message b = BluetoothPanelProtocol.classify(new byte[]{'B'}, 1);
        check(b == BluetoothPanelProtocol.MSG_B && b.length == 1, "B is one byte");
        check(b.direction == BluetoothPanelProtocol.Direction.HOST_TO_KERNEL, "B is Host->Kernel");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'B'), "B is valid visibility feedback");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("new byte[]{'B'}"), "host writes one-byte B");
        check(pairing.contains("BOND_BONDED"), "waits for Android BOND_BONDED");
        check(pairing.contains("waitForRoute") && pairing.contains("route"), "audio route before success");
        BluetoothDiscovery.BondWindow<String> w = new BluetoothDiscovery.BondWindow<>(45, 1_000);
        check(w.start("dev", true, 1_000), "bond window starts");
        check(w.matches("dev") && !w.matches("other"), "only candidate matches");
        w.observeClassicLink("dev");
        check(w.sawClassicLink("dev"), "classic link recorded for candidate");
        check(w.waitForRoute(2_000) == 14_000, "route wait 12s after bond");
        w.waitForGuest(2_000);
        check(w.remaining(2_000) <= 30_000, "guest wait bounded");
        String kernelRef = read("kernel/bluetooth.cpp");
        check(kernelRef.contains("record[0] == 'B'"), "upstream kernel expects B");
        System.out.println("BluetoothPanelBondedFeedbackTest: ok (MOCK)");
    }
}
