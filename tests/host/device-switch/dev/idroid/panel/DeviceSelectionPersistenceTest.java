// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** HOST MOCK: R118-C-FIX-03 device selection persistence safety and D27 defaults (Test 9). */
public final class DeviceSelectionPersistenceTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static void resetCurrent() throws Exception {
        Field f = Device.class.getDeclaredField("current");
        f.setAccessible(true);
        f.set(null, null);
    }

    private static String read(File dir) throws Exception {
        File f = new File(dir, "device");
        return f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "<absent>";
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("r118c-fix03-selection").toFile();
        Context c = new Context(dir);
        resetCurrent();
        check(Device.current(c) == Device.IOS18, "missing selection defaults to D27");
        check("iPhone14,7-ios18".equals(Device.IOS18.model), "D27 model unchanged");
        check("iPhone14,7".equals(Device.IOS18.productType()), "D27 product type unchanged");
        check(Device.listed()[0] == Device.IOS18 && Device.listed().length == 2, "D27 remains first listed");
        check(Device.IOS18.home(c).equals(new File(dir, "ios18")), "D27 guest path ios18 unchanged");
        check("<absent>".equals(read(dir)), "reading default does not write files/device");

        Device.select(c, Device.IOS18);
        check("iPhone14,7-ios18".equals(read(dir)), "D27 selection persisted unchanged");
        check(Device.current(c) == Device.IOS18, "D27 current");
        resetCurrent();
        check(Device.current(c) == Device.IOS18, "D27 reloaded from disk");

        // Selecting D93 persists only files/device; it must not create a D93 Guest directory.
        Device.select(c, Device.IPHONE16PRO);
        check("iPhone17,1-ios18".equals(read(dir)), "D93 selection persisted: " + read(dir));
        check(Device.current(c) == Device.IPHONE16PRO, "D93 current");
        check(!new File(dir, "ios18-iphone16pro").exists(), "Device.select does not create D93 guest directory");
        resetCurrent();
        check(Device.current(c) == Device.IPHONE16PRO, "D93 selection reloaded");

        // Back to D27; a failed write must leave both memory and files/device unchanged.
        Device.select(c, Device.IOS18);
        resetCurrent();
        check(Device.current(c) == Device.IOS18, "D27 selected again");
        File notADir = new File(dir, "not-a-directory");
        Files.write(notADir.toPath(), new byte[] {1});
        boolean failed = false;
        try { Device.select(new Context(notADir), Device.IPHONE16PRO); }
        catch (IllegalStateException expected) { failed = true; }
        check(failed, "unwritable selection throws IllegalStateException");
        check(Device.current(c) == Device.IOS18, "failed write does not move Device.current");
        resetCurrent();
        check(Device.current(c) == Device.IOS18, "failed write leaves D27 on disk: " + read(dir));
        check(!new File(dir, "ios18-iphone16pro").exists(), "failed write does not create D93 guest dir");
        System.out.println("DeviceSelectionPersistenceTest: PASS");
    }
}