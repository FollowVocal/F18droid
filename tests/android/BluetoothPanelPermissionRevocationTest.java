package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelPermissionRevocationTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(BluetoothPowerState.permissionGranted(true, true, true), "both runtime permissions");
        check(!BluetoothPowerState.permissionGranted(true, true, false), "SCAN alone insufficient");
        check(!BluetoothPowerState.permissionGranted(true, false, true), "CONNECT alone insufficient");
        check(!BluetoothPowerState.permissionGranted(false, true, true), "unsupported feature rejected");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.contains("void permissionChanged()"), "permission change hook exists");
        check(power.contains("private void permissionRevoked()"), "revocation cleanup exists");
        int rev = power.indexOf("private void permissionRevoked()");
        int off = power.indexOf("private void off()", rev);
        String body = power.substring(rev, off);
        check(body.contains("pairing.stop()") && body.contains("closeLink()") && body.contains("off()"),
                "revocation stops pairing/link and signals guest off");
        check(power.contains("revokedBlock"), "revoked grant blocks service restart");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("Manifest.permission.BLUETOOTH_SCAN") && link.contains("Manifest.permission.BLUETOOTH_CONNECT"),
                "requires both Nearby devices permissions");
        check(link.contains("static BluetoothLink open(") && link.contains("BluetoothBuildProfile.hostAllowed"), "open gated");
        String manifest = read("app/AndroidManifest.xml");
        check(manifest.contains("targetSdkVersion=\"33\""), "targetSdk remains 33");
        check(manifest.contains("BLUETOOTH_SCAN") && manifest.contains("BLUETOOTH_CONNECT"), "Nearby permissions present");
        check(!manifest.contains("android.permission.BLUETOOTH_ADVERTISE"), "ADVERTISE not added in this round");
        check(manifest.contains("ACCESS_FINE_LOCATION"), "legacy location rationale retained");
        String gatt = read("app/src/dev/idroid/panel/BluetoothGattClient.java");
        check(gatt.contains("!BluetoothLink.permitted(context)"), "GATT stops after revocation");
        String car = read("app/src/dev/idroid/panel/BluetoothCarPlay.java");
        check(car.contains("BluetoothLink.permitted(activity)"), "CarPlay checks permission");
        String inq = read("app/src/dev/idroid/panel/BluetoothInquiry.java");
        check(inq.contains("BluetoothLink.adapter(context)"), "inquiry obtains only permitted adapter");
        System.out.println("BluetoothPanelPermissionRevocationTest: ok (MOCK)");
    }
}
