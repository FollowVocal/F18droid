package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelIapListenerTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message j = BluetoothPanelProtocol.classify(new byte[]{'J'}, 1);
        check(j == BluetoothPanelProtocol.MSG_J && j.length == 1, "J is one byte");
        check(j.direction == BluetoothPanelProtocol.Direction.KERNEL_TO_HOST, "J direction");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("msg[0] == 'J'"), "J branch restored");
        check(link.contains("classic == null || !BluetoothRuntime.iAPBluetooth()"), "J requires active inquiry and runtime iAP");
        check(link.contains("pairing.startCarInquiry(peer)"), "J hands socket to iAP listener");
        String runtime = read("app/src/dev/idroid/panel/BluetoothRuntime.java");
        check(runtime.contains("BluetoothRuntimeRules.KERNEL_WIRELESS_IAP"), "runtime uses pure fail-closed gate");
        check(read("app/src/dev/idroid/panel/BluetoothRuntimeRules.java").contains("KERNEL_WIRELESS_IAP = false"), "kernel iAP path remains closed");
        check(read("app/src/dev/idroid/panel/BluetoothRuntimeRules.java").contains("iAPListenerAllowed"), "iAP fail-closed helper exists");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("startCarInquiry") && pairing.contains("stopCarInquiry"), "CarPlay service lifecycle");
        String car = read("app/src/dev/idroid/panel/BluetoothCarPlay.java");
        check(car.contains("listenUsingRfcommWithServiceRecord"), "listens on upstream CarPlay UUID");
        check(car.contains("getBondState") && car.contains("getName"), "checks bonded peer and MAC");
        check(!BluetoothRuntimeRules.iAPBluetooth(true, false), "iAP runtime gate is off");
        check(!BluetoothRuntimeRules.iAPListenerAllowed(true, true, true, true), "listener closed when runtime flag off");
        System.out.println("BluetoothPanelIapListenerTest: ok (MOCK)");
    }
}
