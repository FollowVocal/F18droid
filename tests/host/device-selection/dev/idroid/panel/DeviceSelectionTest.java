// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** HOST MOCK: R118-B App device selection (D27 default + D93 iPhone17,1). */
public final class DeviceSelectionTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static void resetCurrent() throws Exception {
        Field f = Device.class.getDeclaredField("current");
        f.setAccessible(true);
        f.set(null, null);
    }

    public static void main(String[] args) throws Exception {
        Device[] listed = Device.listed();
        check(listed.length == 2 && listed[0] == Device.IOS18 && listed[1] == Device.IPHONE16PRO, "listed devices");
        check("iPhone 14 (iPhone14,7)".equals(Device.IOS18.displayName()), "D27 display name");
        check("iPhone 16 Pro (iPhone17,1)".equals(Device.IPHONE16PRO.displayName()), "D93 display name");
        check("iPhone 14".equals(Device.current(null).name), "null context keeps D27 default");

        File dir = Files.createTempDirectory("r118b-device").toFile();
        Context c = new Context(dir);
        resetCurrent();
        check(Device.current(c) == Device.IOS18, "missing selection defaults to D27");
        check(Device.IOS18.home(c).equals(new File(dir, "ios18")), "D27 subdirectory changed");

        Device d93 = Device.IPHONE16PRO;
        check("iPhone17,1-ios18".equals(d93.model) && "iPhone 16 Pro".equals(d93.name), "D93 identity");
        check("18.6.2".equals(d93.version) && "22G100".equals(d93.build) && "24.6.0".equals(d93.darwin), "D93 OS");
        check(d93.ipswUrl.contains("iPhone17,1_18.6.2_22G100_Restore.ipsw") && d93.ipswSize == 9850511772L, "D93 IPSW");
        check(d93.members[0].endsWith("DeviceTree.d93ap.im4p") && d93.sizes[0] == 64653L, "D93 DeviceTree member");
        check(d93.members[1].equals("043-19349-102.dmg.aea") && d93.sizes[1] == 1677721600L, "D93 cryptex member");
        check(d93.members[2].equals("043-19259-102.dmg.aea") && d93.sizes[2] == 7180648448L, "D93 system member");
        check(d93.members[3].equals("043-18719-102.dmg.aea") && d93.sizes[3] == 239075328L, "D93 ExclaveOS member");
        check(d93.downloadTotal() == 64653L + 1677721600L + 7180648448L + 239075328L, "D93 download total");
        check(d93.panelWidth == 1206 && d93.aspect == 1206f / 2622f, "D93 display shape");
        for (String m : d93.members) check(!m.contains("d27") && !m.contains("D27"), "D93 member reused D27 name");
        for (String m : Device.IOS18.members) check(!m.contains("d93"), "D27 member reused D93 name");
        Device.select(c, Device.IPHONE16PRO);
        String saved = new String(Files.readAllBytes(new File(dir, "device").toPath()), StandardCharsets.UTF_8);
        check("iPhone17,1-ios18".equals(saved), "D93 selection persisted: " + saved);
        check(Device.current(c) == Device.IPHONE16PRO, "D93 selected in memory");
        resetCurrent();
        check(Device.current(c) == Device.IPHONE16PRO, "D93 selection reloaded from disk");
        check(Device.IPHONE16PRO.home(c).equals(new File(dir, "ios18-iphone16pro")), "D93 independent home");

        Files.write(new File(dir, "device").toPath(), "iPhone99,1-ios18".getBytes(StandardCharsets.UTF_8));
        resetCurrent();
        boolean rejected = false;
        try { Device.current(c); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "unknown saved device must be rejected, not fall back to D27");

        boolean badSelect = false;
        try { Device.select(c, null); } catch (IllegalArgumentException expected) { badSelect = true; }
        check(badSelect, "unknown device selection must be rejected");

        resetCurrent();
        Device.select(c, Device.IOS18);
        resetCurrent();
        check(Device.current(c) == Device.IOS18, "D27 selectable and default behavior kept");

        // R118-C-FIX: a selection that cannot be persisted must throw and must not move current.
        File notADir = new File(dir, "not-a-directory");
        Files.write(notADir.toPath(), new byte[] {1});
        resetCurrent();
        Device.current(c);  // cache D27 from the real files/device
        boolean writeFailed = false;
        try { Device.select(new Context(notADir), Device.IPHONE16PRO); }
        catch (IllegalStateException expected) { writeFailed = true; }
        check(writeFailed, "unwritable device selection must throw, not report success");
        check(Device.current(c) == Device.IOS18, "failed persistence must not move current device");
        resetCurrent();
        check(Device.current(c) == Device.IOS18, "failed persistence left D27 on disk");

        Device unknown = Device.forModel("iPhone99,1-ios18");
        check(unknown == null, "unknown device model is rejected");
        boolean rejectedUnknown = false;
        try { Device.select(c, null); } catch (IllegalArgumentException expected) { rejectedUnknown = true; }
        check(rejectedUnknown, "null target rejected");
        System.out.println("DeviceSelectionTest: PASS");
    }
}
