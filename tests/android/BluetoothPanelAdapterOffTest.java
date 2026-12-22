package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelAdapterOffTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        check(BluetoothPowerState.powerStep(false, true, true, false) == BluetoothPowerState.STEP_PERMISSION, "no permission");
        check(BluetoothPowerState.powerStep(true, true, true, false) == BluetoothPowerState.STEP_ENABLE, "adapter off asks enable");
        check(BluetoothPowerState.powerStep(true, true, false, true) == BluetoothPowerState.STEP_AUTHORIZED, "adapter on authorized");
        check(BluetoothPowerState.powerStep(true, true, false, false) == BluetoothPowerState.STEP_OFF, "unavailable radio guest off");
        BluetoothPowerState state = new BluetoothPowerState();
        state.focus(true); state.linkOpened();
        check(state.canAccess(), "open link can access after adapter on");
        state.noteGuestOff();
        check(state.guestOffCount() == 1 && !state.androidDisableRequested(), "guest off only; never Android disable");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.contains("ACTION_REQUEST_ENABLE"), "uses system enable confirmation");
        check(!power.contains("ACTION_REQUEST_DISABLE") && !power.contains(".disable("), "never disables Android Bluetooth");
        int rec = power.indexOf("void reconcile()");
        int perm = power.indexOf("void permissionChanged()", rec);
        String reconcile = power.substring(rec, perm);
        check(reconcile.contains("off()"), "adapter off routes to guest off");
        check(!reconcile.contains("closeLink()"), "listener stays open for Guest P recovery");
        int off = power.indexOf("private void off()");
        int auth = power.indexOf("private void authorized()", off);
        String offBody = power.substring(off, auth);
        check(!offBody.contains("closeLink()"), "off does not tear down Panel listener");
        check(offBody.contains("link.accessResult(false)"), "off denies current access only");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("if (adapterOn(activity)) return false;"), "P with adapter off stays recoverable");
        check(link.contains("if (recent.hasInput())") && link.contains("requestAccess()"), "P can request Android enable");
        check(link.contains("reconcile.run()"), "P can reconcile later");
        System.out.println("BluetoothPanelAdapterOffTest: ok (MOCK)");
    }
}
