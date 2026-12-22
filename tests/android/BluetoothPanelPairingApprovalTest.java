package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelPairingApprovalTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message y = BluetoothPanelProtocol.classify(new byte[]{'Y'}, 1);
        check(y == BluetoothPanelProtocol.MSG_Y && y.length == 1, "Y is one byte");
        check(y.direction == BluetoothPanelProtocol.Direction.HOST_TO_KERNEL, "Y is Host->Kernel");
        check(BluetoothPanelProtocol.hostResponseAllowed('C', 'Y'), "classic selection yields Y");
        check(BluetoothPanelProtocol.hostResponseAllowed('G', 'Y'), "GATT request yields Y");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'Y'), "visibility yields Y");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("request[0] == '?'"), "approval requires guest '?' confirmation");
        check(pairing.contains("Os.write(fd, new byte[]{'Y'}, 0, 1)"), "writes exact one-byte Y");
        check(pairing.contains("selected == null"), "Y only for approval path without selection");
        check(pairing.contains("valid()"), "revalidates Android bond before approval");
        check(!pairing.contains("LinkKey") && !pairing.contains("createLinkKey"), "host never generates link keys");
        String kernel = read("kernel/bluetooth.cpp");
        check(kernel.contains("record[0] == 'Y'"), "upstream kernel expects Y");
        System.out.println("BluetoothPanelPairingApprovalTest: ok (MOCK)");
    }
}
