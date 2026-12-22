// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: offline manifest/API-37 compatibility source-contract test; no real SDK call is made.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class BluetoothApi37CompileTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        String manifest = read("app/AndroidManifest.xml");
        check(manifest.contains("android:targetSdkVersion=\"33\""), "targetSdk remains 33");
        check(!manifest.contains("android.permission.BLUETOOTH_ADVERTISE"), "ADVERTISE not introduced");
        String build = read("scripts/build-apk.sh");
        check(build.contains("android-36/android.jar"), "formal build remains android-36");
        String link = read("app/src/dev/idroid/panel/BluetoothLink.java");
        check(!link.contains("getTransport") && !link.contains("BluetoothProfile"),
                "no API 37 transport/profile symbols in minimal link");
        check(link.contains("Build.VERSION.SDK_INT >= 31"), "runtime API guard");
        String power = read("app/src/dev/idroid/panel/BluetoothPower.java");
        check(power.contains("Build.VERSION.SDK_INT >= 33"), "receiver flag guard");
        System.out.println("BluetoothApi37CompileTest: ok (MOCK)");
    }
}
