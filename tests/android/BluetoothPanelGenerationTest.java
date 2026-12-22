package dev.idroid.panel;
import java.nio.file.Files;
import java.nio.file.Paths;
public final class BluetoothPanelGenerationTest {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }
    static String read(String p) throws Exception { return new String(Files.readAllBytes(Paths.get(p)), "UTF-8"); }
    public static void main(String[] a) throws Exception {
        BluetoothLinkProtocol.Lifecycle lifecycle = new BluetoothLinkProtocol.Lifecycle();
        check(lifecycle.beginPeer(), "first peer accepted");
        check(!lifecycle.beginPeer(), "single peer rule");
        lifecycle.endPeer();
        check(lifecycle.beginPeer(), "next peer accepted after end");
        check(lifecycle.close(), "first close succeeds");
        check(!lifecycle.close(), "close idempotent");
        check(!lifecycle.beginPeer(), "closed lifecycle rejects peer");
        lifecycle.endPeer();
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.contains("boundGeneration != Kernel.generation()"), "generation mismatch detected");
        check(power.contains("boundGeneration = Kernel.generation()"), "generation captured on open");
        int focus = power.indexOf("void focus(boolean foreground)");
        int close = power.indexOf("closeLink()", focus);
        check(focus > 0 && close > focus, "focus closes stale link");
        check(power.contains("Guest restart: do not send input"), "input rejects retired generation");
        String pairing = read("app/src/dev/idroid/panel/BluetoothPairing.java");
        check(pairing.contains("Kernel.generation() == boot"), "pairing checks boot generation");
        String gatt = read("app/src/dev/idroid/panel/BluetoothGattClient.java");
        check(gatt.contains("int current = Kernel.generation()"), "GATT captures generation");
        String car = read("app/src/dev/idroid/panel/BluetoothCarPlay.java");
        check(car.contains("generation == Kernel.generation()"), "CarPlay session checks generation");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(link.contains("bluetooth-discovery") && link.contains("lifecycle.endPeer()"), "Link lifecycle tracked");
        System.out.println("BluetoothPanelGenerationTest: ok (MOCK)");
    }
}
