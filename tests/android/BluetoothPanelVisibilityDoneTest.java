package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelVisibilityDoneTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message d = BluetoothPanelProtocol.classify(new byte[]{'D'}, 1);
        check(d == BluetoothPanelProtocol.MSG_D && d.length == 1, "D is one byte");
        check(d.direction == BluetoothPanelProtocol.Direction.KERNEL_TO_HOST, "D is read by Host from visibility socket");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("done[0] != 'D'"), "D validated exactly");
        check(link.contains("offers.consume(request)"), "D consumes the pending visibility offer");
        check(link.contains("BluetoothPanelInquiry.idle(activity, adapter)"), "waits for inquiry idle before UI");
        check(link.contains("finishVisibility(peer, true)"), "transfers socket only after D");
        String kernel = read("kernel/bluetooth.cpp");
        check(kernel.contains("send(visibility, \"D\", 1, MSG_NOSIGNAL)"), "read-only kernel sends D");
        check(!link.contains("send(visibility"), "host never writes D");
        System.out.println("BluetoothPanelVisibilityDoneTest: ok (MOCK)");
    }
}
