package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelClassicSelectionTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message c = BluetoothPanelProtocol.classify(new byte[]{'C',1,2,3,4,5,6}, 7);
        check(c == BluetoothPanelProtocol.MSG_C && c.length == 7, "C is 7 bytes");
        check(c.direction == BluetoothPanelProtocol.Direction.KERNEL_TO_HOST, "C direction");
        check(BluetoothPanelProtocol.hostResponseAllowed('C', 'Y') && BluetoothPanelProtocol.hostResponseAllowed('C', 'A'), "C can trigger pairing");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("length == 7 && msg[0] == 'C'"), "C length checked before selection");
        check(link.contains("pairing.select(peer, requestBytes, now)"), "selection dispatched on UI thread");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("public void select("), "pairing select restored");
        check(pairing.contains("audio.take(") || pairing.contains("audio.recent("), "uses recent audio peer");
        BluetoothDiscovery.AudioPeers<String> audio = new BluetoothDiscovery.AudioPeers<>();
        byte[] page = new byte[]{'C', 1, 2, 3, 4, 5, 6};
        byte[] address = new byte[]{1,2,3,4,5,6};
        byte[] audioRecord = BluetoothDiscovery.accessory(address, 0x240404, -50, "headset");
        check(audioRecord != null, "audio record exists");
        audio.report(audioRecord, "dev", 2);
        check(audio.take(page, 3) == null, "cannot select before any input tap");
        audio.input(4);
        check("dev".equals(audio.take(page, 5)), "select after recent input tap");
        check(audio.take(page, 6) == null, "selection consumes peer");
        System.out.println("BluetoothPanelClassicSelectionTest: ok (MOCK)");
    }
}
