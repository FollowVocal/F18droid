package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelRecordLengthTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(BluetoothPanelProtocol.ALL.length == 12, "twelve explicit upstream messages");
        int[] lengths = {1,1,1,7,8,1,1,1,1,1,1,2};
        char[] ids = {'P','I','V','C','G','J','D','B','S','R','Y','A'};
        for (int i = 0; i < ids.length; i++) {
            BluetoothPanelProtocol.Message m = BluetoothPanelProtocol.message(ids[i]);
            check(m != null && m.length == lengths[i], "length mismatch for " + ids[i]);
            byte[] data = new byte[lengths[i]];
            data[0] = (byte) ids[i];
            check(BluetoothPanelProtocol.classify(data, data.length) == m, "classify " + ids[i]);
            if (data.length > 1) check(BluetoothPanelProtocol.classify(data, data.length - 1) == null, "short " + ids[i]);
        }
        check(BluetoothPanelProtocol.classify(new byte[0], 0) == BluetoothPanelProtocol.SILENT_LE, "silent length 0");
        byte[] addr = {1,2,3,4,5,6};
        byte[] min = BluetoothDiscovery.record(addr, 0, true, -127, new byte[]{1});
        check(min != null && min.length == 10, "LE min header 9 + PDU");
        check(BluetoothPanelProtocol.validLeRecordLength(min.length), "min LE length valid");
        byte[] ad = new byte[62];
        byte[] max = BluetoothDiscovery.record(addr, 1, false, 127, ad);
        check(max != null && max.length == 71, "LE max 9+62");
        check(BluetoothPanelProtocol.validLeRecordLength(71), "max LE length valid");
        check(!BluetoothPanelProtocol.validLeRecordLength(72), "72 rejected");
        check(BluetoothDiscovery.record(addr, 2, true, -50, new byte[]{1}) == null, "address type bounded");
        check(BluetoothDiscovery.record(addr, 0, true, -128, new byte[]{1}) == null, "rssi low bounded");
        check(BluetoothDiscovery.record(addr, 0, true, 21, new byte[]{1}) == null, "rssi high bounded");
        check(BluetoothDiscovery.record(addr, 0, true, -50, new byte[63]) == null, "PDU max bounded");
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < 248; i++) name.append('a');
        byte[] acc = BluetoothDiscovery.accessory(addr, 0x240404, -50, name.toString());
        check(acc != null && acc.length == 258, "accessory max 10+248");
        check(BluetoothPanelProtocol.validAccessoryLength(acc.length), "accessory length valid");
        check(BluetoothDiscovery.accessory(addr, 0x240404, -50, name + "b") == null, "overlong name rejected");
        byte[] bond = BluetoothDiscovery.bond(addr, 0x240404, name.toString());
        check(bond != null && bond.length == 257, "bond max 9+248");
        check(BluetoothPanelProtocol.validBondLength(bond.length), "bond length valid");
        check(BluetoothPanelProtocol.validAccessoryLength(9) && !BluetoothPanelProtocol.validAccessoryLength(8), "accessory min");
        check(BluetoothPanelProtocol.validBondLength(9) && !BluetoothPanelProtocol.validBondLength(8), "bond min");
        System.out.println("BluetoothPanelRecordLengthTest: ok (MOCK)");
    }
}
