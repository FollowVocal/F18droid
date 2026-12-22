package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelPeerUidTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(BluetoothLinkProtocol.sameUid(10001, 10001), "same UID accepted");
        check(!BluetoothLinkProtocol.sameUid(10001, 10002), "different UID rejected");
        check(!BluetoothLinkProtocol.sameUid(0, 10001), "root UID rejected unless host");
        java.io.File home = new java.io.File("/tmp/guest-home");
        check(BluetoothLinkProtocol.validSocketPath(new java.io.File(home, "discovery.sock"), home), "exact socket path");
        check(!BluetoothLinkProtocol.validSocketPath(new java.io.File(home, "other.sock"), home), "other name rejected");
        check(!BluetoothLinkProtocol.validSocketPath(new java.io.File("discovery.sock"), home), "relative rejected");
        check(!BluetoothLinkProtocol.validSocketPath(null, home), "null rejected");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("peer.getPeerCredentials().getUid()"), "reads SO_PEERCRED UID");
        check(link.contains("android.os.Process.myUid()"), "compares against host UID");
        check(link.contains("BluetoothLinkProtocol.sameUid("), "uses sameUid helper");
        check(link.contains("st.st_uid != android.os.Process.myUid()"), "socket path owner check retained");
        check(link.contains("Namespace.FILESYSTEM") && link.contains("SOCKET_SEQPACKET"), "socket type and namespace retained");
        check(link.contains("beginPeer()") && link.contains("endPeer()"), "single-peer lifecycle retained");
        int uidCheck = link.indexOf("BluetoothLinkProtocol.sameUid(");
        int handle = link.indexOf("handle(peer)", uidCheck);
        check(uidCheck > 0 && handle > uidCheck, "handle only after UID check");
        System.out.println("BluetoothPanelPeerUidTest: ok (MOCK)");
    }
}
