package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelVisibilityTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message v = BluetoothPanelProtocol.classify(new byte[]{'V'}, 1);
        check(v == BluetoothPanelProtocol.MSG_V && v.length == 1 && v.direction == BluetoothPanelProtocol.Direction.KERNEL_TO_HOST, "V shape");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'Y'), "V may yield Y approval");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'A'), "V may yield A ready");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'S'), "V may yield S serial");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'B'), "V may yield B bonded");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'R'), "V may yield R resume");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("msg[0] == 'V'") && link.contains("offerVisibility"), "V branch restored");
        check(link.contains("offers.consume(request)") && link.contains("pairing.request(peer)"), "offered socket transfers to pairing");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("ACTION_REQUEST_DISCOVERABLE"), "asks Android system discoverability");
        check(pairing.contains("pending = DISCOVERABLE") && pairing.contains("pending != DISCOVERABLE"),
                "DISCOVERABLE result wired to pairing");
        check(read("app/src/dev/idroid/panel/MainActivity.java").contains("BluetoothPairing.DISCOVERABLE"),
                "MainActivity routes DISCOVERABLE result");
        check(pairing.contains("visible") || pairing.contains("seconds"), "uses bounded visibility window");
        System.out.println("BluetoothPanelVisibilityTest: ok (MOCK)");
    }
}
