package dev.idroid.panel;

/** MOCK: R117.1.2.4 guest background 120s minimum interval and 4/120s app budget. */
public final class WifiGuestBackgroundBudgetTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        WifiScanResultGate gate = new WifiScanResultGate();
        int starts = 0;
        int deferredByMinInterval = 0;
        long firstStart = -1L;
        long secondStart = -1L;
        long thirdStart = -1L;
        long lastFreshTimestamp = -1L;
        for (long now = 0L; now <= 240_000L; now += 6_000L) {
            WifiScanResultGate.RequestDecision d =
                    gate.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, now);
            if (d.decision == WifiScanResultGate.DECISION_START) {
                starts++;
                if (firstStart < 0L) firstStart = now;
                else if (secondStart < 0L) secondStart = now;
                else if (thirdStart < 0L) thirdStart = now;
                check(gate.onPlatformStartResult(d.request.id, true, now + 1L),
                        "guest platform accepted");
                lastFreshTimestamp = now + 1_000L;
                int fresh = gate.acceptBroadcast(now + 1_000L, true, true,
                        lastFreshTimestamp, gate.beginRead());
                check(fresh == WifiScanResultGate.RESULT_FRESH, "guest fresh");
            } else if (d.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND
                    && "guest_min_interval".equals(d.reason)) {
                deferredByMinInterval++;
            }
        }
        check(starts == 3, "guest starts once per ~120s, got " + starts);
        check(firstStart == 0L && secondStart == 120_000L && thirdStart == 240_000L,
                "expected starts at 0/120s/240s");
        check(deferredByMinInterval > 0, "background was locally deferred between starts");

        // A 6-second guest poll after the 30s fresh window must not call startScan() every
        // 35-37 seconds as in R117.1.2.3.
        WifiScanResultGate g2 = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision b0 =
                g2.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 0L);
        check(b0.decision == WifiScanResultGate.DECISION_START, "g2 initial");
        g2.onPlatformStartResult(b0.request.id, true, 1L);
        check(g2.acceptBroadcast(1_000L, true, true, 1_000L, g2.beginRead())
                == WifiScanResultGate.RESULT_FRESH, "g2 fresh");
        WifiScanResultGate.RequestDecision b36 =
                g2.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 36_000L);
        check(b36.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "35-37s background start must be prevented");
        check("guest_min_interval".equals(b36.reason), "defer reason guest_min_interval");
        check(g2.dispatchCountInWindow(36_000L) == 1, "only one real background dispatch");

        // Application budget reserves two of four 2-minute slots for foreground requests.
        WifiScanResultGate g3 = new WifiScanResultGate();
        WifiScanResultGate.RequestDecision u1 =
                g3.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 0L);
        check(g3.onPlatformStartResult(u1.request.id, true, 1L), "u1 accepted");
        check(g3.acceptBroadcast(1_000L, true, false, -1L, g3.beginRead())
                == WifiScanResultGate.RESULT_EMPTY_FRESH, "u1 empty fresh");
        WifiScanResultGate.RequestDecision u2 =
                g3.request(WifiScanResultGate.SOURCE_USER_FOREGROUND, 20_000L);
        check(g3.onPlatformStartResult(u2.request.id, true, 20_001L), "u2 accepted");
        check(g3.acceptBroadcast(21_000L, true, false, -1L, g3.beginRead())
                == WifiScanResultGate.RESULT_EMPTY_FRESH, "u2 empty fresh");
        // Clear the post-user guard via lifecycle release, keeping budget history intact.
        g3.setForegroundVisible(false);
        WifiScanResultGate.RequestDecision reserved =
                g3.request(WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 60_000L);
        check(reserved.decision == WifiScanResultGate.DECISION_DEFER_BACKGROUND,
                "background cannot consume reserved foreground slots");
        check("foreground_slots_reserved".equals(reserved.reason),
                "expected foreground_slots_reserved, got " + reserved.reason);
        check(g3.dispatchCountInWindow(60_000L) == 2, "no extra dispatch");

        System.out.println("WifiGuestBackgroundBudgetTest: ok (MOCK)");
    }
}