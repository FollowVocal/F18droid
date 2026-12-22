package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelSilentLeScanTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothPanelProtocol.Message silent = BluetoothPanelProtocol.classify(new byte[0], 0);
        check(silent == BluetoothPanelProtocol.SILENT_LE && silent.length == 0, "zero-byte poll is silent LE");
        BluetoothDiscovery discovery = new BluetoothDiscovery();
        long t = 5_000;
        check(!discovery.request(t).hasInput(), "no scan without input");
        discovery.input(t);
        BluetoothDiscovery.Request request = discovery.request(t + 100);
        check(request.hasInput(), "input creates eligible request");
        check(discovery.reserve(request), "first silent LE scan consumes input");
        check(!discovery.reserve(request), "same request cannot start twice");
        BluetoothDiscovery.Request late = discovery.request(t + 150);
        check(!late.hasInput(), "input consumed after first scan");
        discovery.input(t + 200);
        check(discovery.request(t + 300).hasInput(), "next tap authorizes next scan");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("Os.poll(fds, BluetoothLinkProtocol.FIRST_BYTE_POLL_MS) != 0"), "350ms first-byte poll");
        check(link.contains("discovery.reserve(recent)") && link.contains("peers.begin"), "silent path reserves and resets peers");
        check(link.contains("\"ble-scan\""), "silent scan worker thread");
        String le = read("app/src/dev/idroid/panel/BluetoothLeHost.java");
        for (String token : new String[]{"BluetoothLeScanner", "startScan(callback)", "stopScan(callback)",
                "ScanCallback", "onScanResult", "ScanResult", "ScanRecord", "getRssi",
                "isConnectable", "getBytes()", "BluetoothDiscovery.record", "MacAddress.fromString",
                "getAddressType", "Os.poll(fds, (int) left)"}) {
            check(le.contains(token), "BLE host missing " + token);
        }
        System.out.println("BluetoothPanelSilentLeScanTest: ok (MOCK)");
    }
}
