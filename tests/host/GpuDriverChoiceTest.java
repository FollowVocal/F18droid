package dev.idroid.panel;

import static dev.idroid.panel.GpuInitPolicy.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** R118.2 offline tests: GPU-vendor aware driver preference, safe fallback and settings wiring. */
public class GpuDriverChoiceTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    static List<Driver> list(Driver... d) { return new ArrayList<>(Arrays.asList(d)); }

    public static void main(String[] args) throws Exception {
        // MediaTek / Mali / Immortalis: system driver stays in charge; bundled Turnip is never a candidate.
        List<Driver> mali = availableDrivers(true, true, false, false, true, DriverMode.AUTO);
        check(mali.equals(list(Driver.SYSTEM)), "Mali AUTO excludes bundled Turnip: " + mali);
        check(effectiveDriverMode(DriverMode.TURNIP, turnipCompatible(true, false), false) == DriverMode.AUTO,
              "stale Turnip preference on Mali falls back to Automatic");
        check(!turnipCompatible(true, false), "Turnip incompatible with non-Adreno GPU");
        check(!panvkCompatible(true, false), "PanVK requires Mali kbase");

        // Qualcomm Adreno: Turnip is a valid candidate only when bundled.
        check(availableDrivers(true, true, false, true, false, DriverMode.AUTO)
                        .equals(list(Driver.SYSTEM, Driver.TURNIP)),
              "Adreno AUTO offers system then bundled Turnip");
        check(orderDrivers(availableDrivers(true, true, false, true, false, DriverMode.SYSTEM),
                        DriverMode.SYSTEM, false, Collections.emptyList(), "stamp")
                        .equals(list(Driver.SYSTEM)),
              "Adreno explicit System is system-only after preference ordering");
        check(effectiveDriverMode(DriverMode.TURNIP, turnipCompatible(true, true), false) == DriverMode.TURNIP,
              "Turnip preference retained on compatible Adreno");
        check(effectiveDriverMode(DriverMode.TURNIP, turnipCompatible(false, true), false) == DriverMode.AUTO,
              "Turnip preference dropped if driver absent from package");

        // Explicit Turnip: loads Turnip first; if Turnip fails, safely falls back to the system driver.
        List<Driver> turnipOrder = orderDrivers(list(Driver.SYSTEM, Driver.TURNIP), DriverMode.TURNIP,
                false, Arrays.asList("system", "stamp", ""), "stamp");
        check(turnipOrder.equals(list(Driver.TURNIP, Driver.SYSTEM)), "explicit Turnip puts Turnip first: " + turnipOrder);
        List<Attempt> plan = attempts(Device.PHONE, turnipOrder, true, false, true);
        check(plan.get(0).driver == Driver.TURNIP, "Turnip attempt comes first");
        InitResult fallback = initialise(1, plan, (a, s, i) -> a.driver == Driver.SYSTEM && !a.small && !a.adapt);
        check(fallback.ok && fallback.chosen.driver == Driver.SYSTEM && fallback.attempted.size() == 2,
              "Turnip load failure falls back to system driver: " + fallback.attempted);
        InitResult allFail = initialise(2, plan, (a, s, i) -> false);
        check(!allFail.ok && allFail.chosen == null, "all drivers failing never reports fake GPU success");

        // Explicit System: Turnip failure never causes a hidden Turnip launch.
        List<Attempt> systemOnly = attempts(Device.PHONE,
                orderDrivers(list(Driver.SYSTEM, Driver.TURNIP), DriverMode.SYSTEM, true,
                        Arrays.asList("turnip", "stamp", "small"), "stamp"), true, false, true);
        check(systemOnly.stream().noneMatch(a -> a.driver == Driver.TURNIP), "explicit System plan has no Turnip attempt");

        // PanVK: only on Mali kbase when packaged; stale explicit PanVK on Adreno falls back to Auto.
        check(availableDrivers(true, false, true, false, true, DriverMode.AUTO)
                        .equals(list(Driver.SYSTEM, Driver.PANVK)),
              "Mali with packaged PanVK keeps system first plus PanVK candidate");
        check(effectiveDriverMode(DriverMode.PANVK, false, panvkCompatible(true, false)) == DriverMode.AUTO,
              "PanVK preference dropped without Mali kbase");

        // Source-level wiring guards.
        Path repo = Paths.get(System.getProperty("r116108.repo", System.getProperty("user.dir"))).toAbsolutePath().normalize();
        String gpu = new String(Files.readAllBytes(repo.resolve("app/src/dev/idroid/panel/Gpu.java")), StandardCharsets.UTF_8);
        String settings = new String(Files.readAllBytes(repo.resolve("app/src/dev/idroid/panel/SettingsActivity.java")), StandardCharsets.UTF_8);
        String buildGpu = new String(Files.readAllBytes(repo.resolve("scripts/build-gpu.sh")), StandardCharsets.UTF_8);
        check(gpu.contains("GpuInitPolicy.availableDrivers("), "Gpu uses vendor-aware availableDrivers");
        check(gpu.contains("GpuInitPolicy.effectiveDriverMode("), "Gpu sanitizes saved driver mode");
        check(gpu.contains("new File(\"/dev/kgsl-3d0\")"), "Gpu detects Qualcomm KGSL");
        check(settings.contains("chooseGpuDriver(") && settings.contains("Gpu.lastLoaded("),
              "Settings exposes driver choice and renders actual loaded driver");
        check(settings.contains("Gpu.turnipSupported(this)"), "Settings only offers Turnip where supported");
        check(buildGpu.contains("set -- lib bundle host driver"), "PR #1: Turnip is in default GPU build");
        check(buildGpu.contains("-Dandroid-strict=false"), "Turnip build keeps real extension advertisement");
        check(!gpu.contains("VK_KHR_maintenance8"), "Java does not fake Vulkan extensions");

        if (fails > 0) { System.out.println("GpuDriverChoiceTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("GpuDriverChoiceTest: ALL PASSED");
    }
}
