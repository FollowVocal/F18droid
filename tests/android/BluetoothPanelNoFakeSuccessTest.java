package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelNoFakeSuccessTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(!BluetoothRuntimeRules.iAPBluetooth(true, false), "iAP runtime disabled");
        check(!BluetoothRuntimeRules.iAPListenerAllowed(true, true, true, true), "J fails closed without kernel flag");
        check(!BluetoothBuildProfileRules.openAllowed("iPhone14,7", "22G100", "24.6.0", true, true, true),
                "22G100 Host open fails closed");
        check(!BluetoothPanelProtocol.hostResponseAllowed('P', 'A'), "P cannot produce A fake ready");
        check(!BluetoothPanelProtocol.hostResponseAllowed('I', 'Y'), "I cannot produce Y");
        check(!BluetoothPanelProtocol.hostResponseAllowed('J', 'S'), "J cannot fake serial");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(!pairing.contains("setBondState("), "never writes Android bond state");
        check(!pairing.contains("LinkKey") && !pairing.contains("linkKey("), "never generates link key");
        check(pairing.contains("selected.getBondState() != BluetoothDevice.BOND_NONE"), "system bond must be fresh");
        check(pairing.contains("bonded.getBondState() != BluetoothDevice.BOND_BONDED"), "requires real Android bond");
        String gatt = read("app/src/dev/idroid/panel/BluetoothGattClient.java");
        check(!gatt.contains("onServicesDiscovered(this") && !gatt.contains("onCharacteristicRead(this"),
                "callbacks are never self-invoked");
        check(gatt.contains("status != BluetoothStatusCodes.SUCCESS"), "checks real status");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("BluetoothLinkProtocol.classify(msg, length)"), "P uses real classifier");
        String kernel = read("kernel/bluetooth.cpp");
        check(kernel.contains("0xfe29"), "22G100 vendor pending handler preserved in kernel");
        check(kernel.contains("PENDING") || kernel.contains("pending"), "pending status preserved");
        System.out.println("BluetoothPanelNoFakeSuccessTest: ok (MOCK)");
    }
}
