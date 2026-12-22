package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelLinkKeyResumeTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message r = BluetoothPanelProtocol.classify(new byte[]{'R'}, 1);
        check(r == BluetoothPanelProtocol.MSG_R && r.length == 1, "R is one byte");
        check(r.direction == BluetoothPanelProtocol.Direction.HOST_TO_KERNEL, "R direction");
        check(BluetoothPanelProtocol.hostResponseAllowed('V', 'R'), "R is visibility resume feedback");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("new byte[]{'R'}"), "host writes one-byte R");
        check(pairing.contains("resume = !routed"), "R only resumes when not routed");
        check(pairing.contains("BluetoothOutput.keySize"), "resume checks encryption key size");
        String kernelRef = read("kernel/bluetooth.cpp");
        check(kernelRef.contains("record[0] == 'R'"), "upstream kernel expects R");
        check(!pairing.contains("setPin(") && !pairing.contains("setPairingConfirmation"), "no fake pairing bypass");
        System.out.println("BluetoothPanelLinkKeyResumeTest: ok (MOCK)");
    }
}
