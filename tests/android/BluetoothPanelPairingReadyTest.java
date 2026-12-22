package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelPairingReadyTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message ready = BluetoothPanelProtocol.classify(new byte[]{'A', 16}, 2);
        check(ready == BluetoothPanelProtocol.MSG_A && ready.length == 2, "A is two bytes");
        check(ready.direction == BluetoothPanelProtocol.Direction.HOST_TO_KERNEL, "A direction");
        check(BluetoothPanelProtocol.classify(new byte[]{'A'}, 1) == null, "A without key size rejected");
        check(BluetoothPanelProtocol.hostResponseAllowed('C', 'A'), "classic selection yields A");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("car == null ? 'A' : 'S'"), "A key-size record selected for classic");
        check(pairing.contains("Os.write(fd, verified, 0, 2) == 2"), "writes exactly two bytes");
        check(pairing.contains("size > 0"), "requires positive classic key size");
        check(pairing.contains("valid()"), "checks Android bond before ready");
        check(!pairing.contains("(byte) 'A', 0"), "A never padded with extra fields");
        String output = read("app/src/dev/idroid/panel/BluetoothOutput.java");
        check(output.contains("keySize"), "output shares key size guard");
        String car = read("app/src/dev/idroid/panel/BluetoothCarPlay.java");
        check(car.contains("keySize"), "CarPlay exposes key size guard");
        check(!pairing.contains("BOND_BONDED = true"), "never fakes Android bond state");
        System.out.println("BluetoothPanelPairingReadyTest: ok (MOCK)");
    }
}
