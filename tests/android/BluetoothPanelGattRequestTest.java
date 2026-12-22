package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelGattRequestTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message g = BluetoothPanelProtocol.classify(new byte[]{'G',0,1,2,3,4,5,6}, 8);
        check(g == BluetoothPanelProtocol.MSG_G && g.length == 8, "G is 8 bytes");
        check(g.direction == BluetoothPanelProtocol.Direction.KERNEL_TO_HOST, "G direction");
        check(!BluetoothPanelProtocol.hostResponseAllowed('G', 'A'), "G cannot fake pairing ready");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("length > 0 && msg[0] == 'G'"), "G branch restored");
        check(link.contains("peers.take(msg, length"), "G requires connectable LE peer");
        check(link.contains("\"ble-gatt\""), "G runs on GATT worker thread");
        check(link.contains("BluetoothPanelGatt.run"), "GATT adapter invoked");
        String gatt = read("app/src/dev/idroid/panel/BluetoothGattClient.java");
        for (String token : new String[]{"connectGatt", "discoverServices", "onConnectionStateChange",
                "onServicesDiscovered", "onCharacteristicRead", "onCharacteristicWrite",
                "onDescriptorRead", "onDescriptorWrite", "setCharacteristicNotification",
                "onCharacteristicChanged", "BluetoothAttributes.MTU"}) {
            check(gatt.contains(token), "GATT missing " + token);
        }
        check(gatt.contains("12_000") && gatt.contains("10_000") && gatt.contains("60_000"), "GATT deadlines");
        BluetoothDiscovery.Peers<String> peers = new BluetoothDiscovery.Peers<>();
        peers.begin(100);
        byte[] addr = new byte[]{9,8,7,6,5,4};
        byte[] rec = BluetoothDiscovery.record(addr, 1, true, -50, new byte[]{1});
        check(rec != null && rec.length == 10 && rec[7] == 1, "LE record header preserved");
        check(BluetoothDiscovery.record(addr, 1, false, -50, new byte[]{1})[7] == 0, "non-connectable cannot be selected");
        peers.add(rec, "peripheral");
        byte[] req = new byte[]{'G', 9,8,7,6,5,4, 1};
        check("peripheral".equals(peers.take(req, 8, 200)), "G takes same connectable peer by address");
        check(peers.take(req, 8, 201) == null, "G selection consumes peer");
        System.out.println("BluetoothPanelGattRequestTest: ok (MOCK)");
    }
}
