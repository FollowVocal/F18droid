package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelLegacyBridgeIsolationTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(BluetoothHostState.canPair(true, true, true, BluetoothHostState.BOND_NONE), "pure policy can pair");
        check(!BluetoothHostState.canPair(false, true, true, BluetoothHostState.BOND_NONE), "unsupported cannot pair");
        check(!BluetoothHostState.canPair(true, false, true, BluetoothHostState.BOND_NONE), "adapter off cannot pair");
        check(!BluetoothHostState.canPair(true, true, false, BluetoothHostState.BOND_NONE), "permission needed");
        String bridge = read("app/src/dev/idroid/panel/BluetoothHostBridge.java");
        check(bridge.contains("LEGACY_TRANSITION_READ_ONLY"), "marked LEGACY");
        check(bridge.contains("LEGACY / TRANSITION"), "comment migrated");
        int pair = bridge.indexOf("static boolean pair(");
        int pairBody = bridge.indexOf("return false;", pair);
        int pairHist = bridge.indexOf("/* historical implementation", pair);
        check(pair > 0 && pairBody > pair && pairBody < pairHist, "pair returns false before historical block");
        int scan = bridge.indexOf("static boolean startScan(");
        int scanRet = bridge.indexOf("return false;", scan);
        int scanHist = bridge.indexOf("/* historical implementation", scan);
        check(scan > 0 && scanRet > scan && scanRet < scanHist, "startScan blocked before historical block");
        check(bridge.contains("listener.onError(\"legacy_read_only\")"), "scan reports legacy read only");
        int gatt = bridge.indexOf("static BluetoothGattClient connectGatt(");
        int gattRet = bridge.indexOf("return null;", gatt);
        int gattHist = bridge.indexOf("/* historical implementation", gatt);
        check(gatt > 0 && gattRet > gatt && gattRet < gattHist, "connectGatt returns null before historical block");
        int stop = bridge.indexOf("static void stopScan()");
        int stopEnd = bridge.indexOf("}", stop);
        String stopBody = bridge.substring(stop, stopEnd);
        check(stopBody.contains("state.endScan()") && !stopBody.contains("Bluetooth"), "stopScan only clears state");
        String activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java");
        check(!activity.contains("BluetoothHostBridge.startScan("), "UI never starts legacy scan");
        check(!activity.contains("BluetoothHostBridge.pair("), "UI never starts legacy pairing");
        check(!activity.contains("BluetoothHostBridge.connectGatt("), "UI never starts legacy GATT");
        check(activity.contains("BluetoothHostBridge.stopScan()"), "UI only clears stale state");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(!link.contains("BluetoothHostBridge") && !power.contains("BluetoothHostBridge"),
                "new Host protocol does not reference legacy bridge");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(!pairing.contains("BluetoothHostBridge"), "pairing isolated from legacy bridge");
        System.out.println("BluetoothPanelLegacyBridgeIsolationTest: ok (MOCK)");
    }
}
