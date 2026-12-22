package dev.idroid.panel;

import static dev.idroid.panel.GpuInitPolicy.*;
import java.util.*;

/** R116.10.8 offline MOCK tests for pipeline/host failure fallback; no fake success is allowed. */
public class PipelineFallbackTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    static List<Driver> list(Driver... d) { return new ArrayList<>(Arrays.asList(d)); }
    public static void main(String[] args) {
        List<Attempt> plan = attempts(Device.PHONE, list(Driver.SYSTEM, Driver.TURNIP), true, false, true);
        InitResult failedThenTurnip = initialise(1, plan, (a, s, i) -> a.driver == Driver.TURNIP && !a.small);
        check(failedThenTurnip.ok && failedThenTurnip.chosen.driver == Driver.TURNIP,
              "MOCK: system pipeline failure falls through to Turnip only when Turnip succeeds");
        check(!failedThenTurnip.attempted.contains(failedThenTurnip.chosen) == false,
              "MOCK: chosen attempt is recorded");
        InitResult allFail = initialise(2, plan, (a, s, i) -> false);
        check(!allFail.ok && allFail.chosen == null && "all attempts failed".equals(allFail.failure),
              "MOCK: all pipeline/host failures report failure, never fake success");
        check(allFail.attempted.size() == plan.size(),
              "MOCK: every attempt is tried before CPU fallback decision");
        if (fails > 0) { System.out.println("PipelineFallbackTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("PipelineFallbackTest: PASS (MOCK host/pipeline fallback)");
    }
}
