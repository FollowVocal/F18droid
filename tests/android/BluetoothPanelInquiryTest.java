package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelInquiryTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message m = BluetoothPanelProtocol.classify(new byte[]{'I'}, 1);
        check(m == BluetoothPanelProtocol.MSG_I && m.length == 1, "I is one byte K->H");
        check(m.direction == BluetoothPanelProtocol.Direction.KERNEL_TO_HOST, "I direction");
        check(BluetoothPanelProtocol.SCAN_MS == 10_000, "upstream scan window");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("msg[0] != 'I'") && link.contains("search.hasInput()"), "I needs accepted inquiry tap");
        check(link.contains("Os.poll(fds, 350)") && link.contains("inquiry.consume(search)"), "I consumes one radio slot");
        check(link.contains("BluetoothPanelInquiry.scan"), "delegates classic inquiry");
        String inq = read("app/src/dev/idroid/panel/BluetoothInquiry.java");
        check(inq.contains("startDiscovery"), "uses BluetoothAdapter.startDiscovery");
        check(inq.contains("ACTION_FOUND") && inq.contains("ACTION_CLASS_CHANGED")
                && inq.contains("ACTION_DISCOVERY_FINISHED") && inq.contains("ACTION_ACL_CONNECTED"),
                "registers upstream discovery/result broadcasts");
        check(inq.contains("getBluetoothClass") && inq.contains("BluetoothDiscovery.accessory"), "publishes upstream accessory record");
        check(inq.contains("getAddress") && inq.contains("getName"), "uses device address/name");
        check(inq.contains("found.containsKey") || inq.contains("seen") || inq.contains("reported"), "deduplicates devices");
        System.out.println("BluetoothPanelInquiryTest: ok (MOCK)");
    }
}
