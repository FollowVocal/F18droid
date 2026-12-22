package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelDisconnectTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothLinkProtocol.Lifecycle l = new BluetoothLinkProtocol.Lifecycle();
        check(l.beginPeer(), "peer opens");
        l.endPeer();
        check(l.beginPeer(), "peer reopens after disconnect");
        check(l.close(), "listener close");
        check(!l.beginPeer(), "no peer after shutdown");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("synchronized void close()"), "close method exists");
        check(link.contains("if (!lifecycle.close()) return;"), "close idempotent guard");
        for (String field : new String[]{"bound", "current", "le", "classic", "visibility", "gatt"}) {
            check(link.contains("if (" + field + " != null) shutdown(" + field + ".getFileDescriptor())")
                    || link.contains("shutdown(" + field + ".getFileDescriptor())"), "closes " + field);
        }
        check(link.contains("peers.clear()") && link.contains("discovery.pause()") && link.contains("inquiry.pause()")
                && link.contains("offers.pause()"), "scan state cleared on close");
        check(link.contains("listener.close()") && link.contains("bound.close()"), "server socket closed");
        String gatt = read("app/src/dev/idroid/panel/BluetoothGattClient.java");
        check(gatt.contains("private void stop()") && gatt.contains("gatt.close()"), "GATT closes client");
        check(gatt.contains("BluetoothLink.shutdown(fd)"), "GATT shutdowns socket");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("void stop()") && pairing.contains("stopOutput()") && pairing.contains("car.close()"),
                "pairing cleanup closes all peers");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.contains("void stop()") && power.contains("pairing.stop()") && power.contains("closeLink()"),
                "power stop closes link and pairing");
        System.out.println("BluetoothPanelDisconnectTest: ok (MOCK)");
    }
}
