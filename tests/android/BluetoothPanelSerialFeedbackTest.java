package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelSerialFeedbackTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message s = BluetoothPanelProtocol.classify(new byte[]{'S'}, 1);
        check(s == BluetoothPanelProtocol.MSG_S && s.length == 1, "S is one byte");
        check(s.direction == BluetoothPanelProtocol.Direction.HOST_TO_KERNEL, "S direction");
        check(BluetoothPanelProtocol.hostResponseAllowed('C', 'S'), "S is classic feedback");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("new byte[]{'S'}"), "writes one-byte serial hint");
        check(pairing.contains("car != null"), "draws serial path from car peer");
        String output = read("app/src/dev/idroid/panel/BluetoothOutput.java");
        check(output.contains("keySize") && output.contains("A2DP"), "serial path keeps A2DP key-size guard");
        check(!output.contains("startDiscovery"), "audio output does not start classic discovery");
        byte[] bond = BluetoothDiscovery.bond(new byte[]{1,2,3,4,5,6}, 0x240404, "headset");
        check(bond != null && bond.length == 9 + "headset".length(), "bond record format");
        check(BluetoothPanelProtocol.validBondLength(bond.length), "bond length accepted");
        String kernelRef = read("kernel/bluetooth.cpp");
        check(kernelRef.contains("record[0] == 'S'"), "upstream kernel expects S");
        System.out.println("BluetoothPanelSerialFeedbackTest: ok (MOCK)");
    }
}
