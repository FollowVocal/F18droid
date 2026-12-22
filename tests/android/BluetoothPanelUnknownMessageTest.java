package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelUnknownMessageTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(BluetoothPanelProtocol.unknownRejected('Z'), "Z unknown");
        check(BluetoothPanelProtocol.unknownRejected('L'), "L must not be invented");
        check(BluetoothPanelProtocol.message('L') == null, "no L descriptor");
        check(BluetoothPanelProtocol.classify(new byte[]{'Z'}, 1) == null, "unknown record rejected");
        check(BluetoothPanelProtocol.classify(new byte[]{'P', 0}, 2) == null, "overlong P rejected");
        check(BluetoothPanelProtocol.classify(new byte[]{'C', 1, 2, 3, 4, 5}, 6) == null, "short C rejected");
        check(BluetoothPanelProtocol.classify(new byte[]{'G', 0, 1, 2, 3, 4, 5, 6, 7}, 9) == null, "oversized G rejected");
        for (char unknown : new char[]{'L','Q','X','Z','a','p'}) {
            check(BluetoothPanelProtocol.message(unknown) == null, "no invented message " + unknown);
        }
        check(!BluetoothPanelProtocol.hostResponseAllowed('Z', 'Y'), "unknown request has no response");
        check(!BluetoothPanelProtocol.hostResponseAllowed('P', 'Y'), "P has no response record");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("if (length != 1) return false;"), "unknown length fails closed");
        check(link.contains("if (!transferred)") && link.contains("peer.close()"), "unhandled peer socket closed");
        String kernel = read("kernel/bluetooth.cpp");
        check(!kernel.contains("record[0] == 'L'"), "no new L message introduced");
        System.out.println("BluetoothPanelUnknownMessageTest: ok (MOCK)");
    }
}
