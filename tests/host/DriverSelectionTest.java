package dev.idroid.panel;

import static dev.idroid.panel.GpuInitPolicy.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** R116.10.8 offline DriverSelection test: native first, Turnip conditional, safe fallback. */
public class DriverSelectionTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    static List<Driver> list(Driver... d) { return new ArrayList<>(Arrays.asList(d)); }
    public static void main(String[] args) throws Exception {
        List<Driver> auto = orderDrivers(list(Driver.SYSTEM, Driver.TURNIP), DriverMode.AUTO, false, Collections.emptyList(), "stamp");
        check(auto.equals(list(Driver.SYSTEM, Driver.TURNIP)), "native/system driver is first in Auto");
        List<Driver> t = orderDrivers(list(Driver.SYSTEM, Driver.TURNIP), DriverMode.AUTO, true, Collections.emptyList(), "stamp");
        check(t.equals(list(Driver.TURNIP, Driver.SYSTEM)), "Turnip is promoted only when conditionally selected");
        check(!includePanvk(false, true, DriverMode.AUTO), "PanVK requires packaged driver in Auto");
        check(includePanvk(true, true, DriverMode.AUTO), "PanVK candidate enabled when packaged+Mali kbase");
        check(includePanvk(true, false, DriverMode.PANVK), "explicit PanVK test mode allowed when packaged");
        List<Attempt> plan = attempts(Device.PHONE, list(Driver.SYSTEM, Driver.TURNIP), true, false, true);
        InitResult simulateFail = initialise(1, plan, (a, s, i) -> false);
        check(!simulateFail.ok && simulateFail.chosen == null,
              "MOCK: a failed driver never reports GPU success; caller must use CPU fallback");
        InitResult later = initialise(2, plan, (a, s, i) -> a.driver == Driver.TURNIP && !a.small);
        check(later.ok && later.chosen.driver == Driver.TURNIP,
              "MOCK: failure safely falls through to next driver candidate");
        Path repo = Paths.get(System.getProperty("r116108.repo", System.getProperty("user.dir"))).toAbsolutePath().normalize();
        String gpu = new String(Files.readAllBytes(repo.resolve("app/src/dev/idroid/panel/Gpu.java")), StandardCharsets.UTF_8);
        check(gpu.contains("private static final String DRIVER = \"gpu-driver\""), "driver name is recorded in gpu-driver");
        check(gpu.contains("a.driver.id + \"\\n\" + stamp(c)"), "driver record includes package/system stamp");
        check(gpu.contains("Log.w(TAG, \"no GPU's host (files/gpu-host.log): drawing on the CPU\")"),
              "CPU fallback is explicit in logs");
        if (fails > 0) { System.out.println("DriverSelectionTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("DriverSelectionTest: PASS (native->probe->Turnip->CPU model + source checks; MOCK policy)");
    }
}
