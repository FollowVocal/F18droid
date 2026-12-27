package dev.idroid.panel;
import static dev.idroid.panel.GpuInitPolicy.*;
import java.util.*;

public class GpuInitPolicyTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    static List<String> names(List<Attempt> o) { List<String> r = new ArrayList<>(); for (Attempt a : o) r.add(a.toString()); return r; }
    static List<Driver> list(Driver... d) { return new ArrayList<>(Arrays.asList(d)); }
    public static void main(String[] args) {
        // 1. Fresh Auto: system full floor, then system small floor, then system adapter, no legacy reorder.
        List<Attempt> auto = GpuInitPolicy.attempts(Device.PHONE, list(Driver.SYSTEM, Driver.TURNIP), true, false, true);
        check(names(auto).equals(Arrays.asList("system", "turnip", "system:small", "system:adapt", "turnip:small")),
              "1 fresh Auto (phone, shim+turnip) default order: " + names(auto));
        List<Driver> orderedAuto = GpuInitPolicy.orderDrivers(list(Driver.SYSTEM, Driver.TURNIP), DriverMode.AUTO, false, Collections.emptyList(), "stamp");
        check(orderedAuto.equals(list(Driver.SYSTEM, Driver.TURNIP)), "1 orderDrivers Auto preserves system first");

        // 2. Explicit System is system-only even with saved Turnip (R118.2: config matches loaded driver).
        List<Driver> sys = GpuInitPolicy.orderDrivers(list(Driver.SYSTEM, Driver.TURNIP), DriverMode.SYSTEM, true,
                Arrays.asList("turnip", "stamp", ""), "stamp");
        check(sys.equals(list(Driver.SYSTEM)), "2 Explicit System keeps only System: " + sys);
        List<Attempt> sysAttempts = GpuInitPolicy.attempts(Device.PHONE, sys, true, false, true);
        check(names(sysAttempts).get(0).equals("system") && names(sysAttempts).contains("system:small")
                && !names(sysAttempts).contains("turnip"), "2 Explicit System plan has no Turnip: " + names(sysAttempts));

        // 3. Explicit Turnip puts Turnip first in every mode.
        List<Driver> turnip = GpuInitPolicy.orderDrivers(list(Driver.SYSTEM, Driver.TURNIP), DriverMode.TURNIP, false,
                Arrays.asList("system", "stamp", ""), "stamp");
        check(turnip.equals(list(Driver.TURNIP, Driver.SYSTEM)), "3 Explicit Turnip first: " + turnip);
        List<Attempt> turnipAttempts = GpuInitPolicy.attempts(Device.PHONE, turnip, true, false, true);
        check(names(turnipAttempts).get(0).equals("turnip") && names(turnipAttempts).contains("turnip:small"), "3 Explicit Turnip full+small attempts");

        // 4. Explicit PanVK: needs packaged, explicit bypasses kbase, PanVK full then PanVK small before system small/adapter.
        check(GpuInitPolicy.includePanvk(true, false, DriverMode.PANVK), "4 PanVK explicit bypasses kbase");
        check(!GpuInitPolicy.includePanvk(false, true, DriverMode.PANVK), "4 PanVK explicit still requires packaged lib");
        check(GpuInitPolicy.includePanvk(true, true, DriverMode.AUTO) && !GpuInitPolicy.includePanvk(true, false, DriverMode.AUTO),
              "4 PanVK Auto requires kbase");
        List<Driver> panvk = GpuInitPolicy.orderDrivers(list(Driver.SYSTEM, Driver.PANVK), DriverMode.PANVK, false,
                Collections.emptyList(), "stamp");
        check(panvk.equals(list(Driver.PANVK, Driver.SYSTEM)), "4 Explicit PanVK first: " + panvk);
        List<Attempt> panAttempts = GpuInitPolicy.attempts(Device.PHONE, panvk, true, false, true);
        check(names(panAttempts).equals(Arrays.asList("panvk", "system", "panvk:small", "system:small", "system:adapt")),
              "4 PanVK small precedes system small/adapter: " + names(panAttempts));

        // 5. Last successful driver remembered (stamped) is promoted; stale stamp ignored.
        List<Attempt> remembered = GpuInitPolicy.attempts(Device.PHONE, list(Driver.TURNIP, Driver.SYSTEM), true, false, true);
        GpuInitPolicy.promoteRemembered(remembered, Arrays.asList("turnip", "stamp", "small"), "stamp");
        check(names(remembered).get(0).equals("turnip:small"), "5 remembered turnip:small promoted: " + names(remembered));
        List<Attempt> rememberedSys = GpuInitPolicy.attempts(Device.PHONE, list(Driver.SYSTEM, Driver.TURNIP), true, false, true);
        GpuInitPolicy.promoteRemembered(rememberedSys, Arrays.asList("system", "stamp", "small"), "stamp");
        check(names(rememberedSys).get(0).equals("system:small"), "5 remembered system:small promoted when system is head: " + names(rememberedSys));
        List<Attempt> stale = GpuInitPolicy.attempts(Device.PHONE, list(Driver.SYSTEM, Driver.TURNIP), true, false, true);
        GpuInitPolicy.promoteRemembered(stale, Arrays.asList("turnip", "old-stamp", "small"), "new-stamp");
        check(names(stale).get(0).equals("system"), "5 stale stamp does not promote: " + names(stale));

        // 6. Driver load failure moves on to the next attempt (Turnip fails to load -> system small).
        InitResult r6 = GpuInitPolicy.initialise(1, auto, (a, s, i) -> a.driver != Driver.TURNIP && i != 0 && !a.adapt);
        check(r6.ok && r6.chosen.toString().equals("system:small") && r6.attempted.size() == 3,
              "6 load failure continues: " + r6.chosen + " tried=" + r6.attempted);

        // 7. Full floor failure falls through to small floor; probe failure on full does not stop.
        InitResult r7 = GpuInitPolicy.initialise(2, auto, (a, s, i) -> a.toString().equals("system:small"));
        check(r7.ok && r7.chosen.toString().equals("system:small") && r7.attempted.size() == 3,
              "7 full floor failure -> small floor: tried=" + r7.attempted);

        // 8. Small floor fails -> adapter attempt is reached.
        InitResult r8 = GpuInitPolicy.initialise(3, auto, (a, s, i) -> a.adapt);
        check(r8.ok && r8.chosen.toString().equals("system:adapt") && r8.attempted.size() == 4,
              "8 small floor failure -> adapter: tried=" + r8.attempted);

        // 9. Adapter fallback: adapter attempt fails -> next driver small floor is tried.
        InitResult r9 = GpuInitPolicy.initialise(4, auto, (a, s, i) -> a.toString().equals("turnip:small"));
        check(r9.ok && "turnip:small".equals(r9.chosen.toString()) && r9.attempted.size() == 5,
              "9 adapter fallback continues: tried=" + r9.attempted);
        // adapter attempt carries --adapt marker in its mode
        check(auto.stream().filter(a -> a.adapt).findFirst().orElse(null).mode().equals("adapt"), "9 adapter attempt mode=adapt");

        // 10. Multiple consecutive initialisations use fresh sessions; failure in run 1 does not poison run 2.
        List<Integer> sockets = new ArrayList<>();
        InitResult first = GpuInitPolicy.initialise(10, auto, (a, s, i) -> { sockets.add(s.openAttemptSocket(a)); return false; });
        InitResult second = GpuInitPolicy.initialise(11, auto, (a, s, i) -> { sockets.add(s.openAttemptSocket(a)); return i == 0; });
        check(!first.ok && second.ok && second.chosen.toString().equals("system") && second.attempted.size() == 1,
              "10 repeated init isolated: first failed, second fresh success");
        check(first.attempted.size() == 5 && second.attempted.size() == 1 && second.chosen != first.chosen,
              "10 prior result untouched and new session chosen");
        Set<Integer> uniq = new HashSet<>(sockets);
        check(uniq.size() == sockets.size(), "10 per-attempt sockets unique across sessions: " + sockets.size());

        // 11. All attempts fail -> process exits with failure and no chosen attempt.
        InitResult r11 = GpuInitPolicy.initialise(12, auto, (a, s, i) -> false);
        check(!r11.ok && r11.chosen == null && r11.attempted.size() == auto.size() && "all attempts failed".equals(r11.failure),
              "11 all fail => host exit failure path: " + r11.failure);

        // 12. Socket/temp isolation: callback throwing cannot skip closing the attempt socket, next attempt is clean.
        final boolean[] nextClean = {false};
        InitResult r12 = GpuInitPolicy.initialise(13, Arrays.asList(auto.get(0), auto.get(1)), (a, s, i) -> {
            if (i == 0) { s.openAttemptSocket(a); s.ownerFinished = true; throw new RuntimeException("simulated crash"); }
            nextClean[0] = !s.ownerFinished && s.current == a;
            return !s.ownerFinished;
        });
        check(r12.ok && nextClean[0] && r12.attempted.size() == 2, "12 crash in attempt leaves next attempt with clean session state");

        // Additional guard: existing device/profile not modified by attempts()
        List<Attempt> pad = GpuInitPolicy.attempts(Device.PAD, list(Driver.SYSTEM, Driver.TURNIP), true, false, true);
        check(names(pad).contains("system:adapt") && names(pad).get(0).equals("system"), "PAD still has system full + adapter fallback");
        List<Attempt> watch = GpuInitPolicy.attempts(Device.WATCH, list(Driver.SYSTEM), true, false, true);
        check(names(watch).equals(Arrays.asList("system", "system:small", "system:adapt")),
              "WATCH follows upstream attempts(): full, small, then adapter when shim present: " + names(watch));

        if (fails > 0) { System.out.println("GpuInitPolicyTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("GpuInitPolicyTest: ALL PASSED (" + (args.length == 0 ? "12 scenarios + guards" : "") + ")");
    }
}
