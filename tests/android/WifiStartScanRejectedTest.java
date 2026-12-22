// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline startScan-return-false classification test; no Android runtime or radio.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class WifiStartScanRejectedTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        String wifi = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/WifiLink.java")), StandardCharsets.UTF_8);
        check(wifi.contains("boolean accepted = wm.startScan();"),
                "captures startScan boolean return");
        check(wifi.contains("if (!accepted)"), "handles false startScan return");
        check(wifi.contains("SCAN_START_REJECTED"),
                "false return has distinct log category");
        check(wifi.contains("startScanReturn="), "logs startScan return value");
        check(wifi.contains("if (wm == null)"), "handles missing WifiManager");

        // A false return completes the request as START_FAILED, not as throttling.
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);
        WifiScanResultGate.RequestDecision d = gate.request(
                WifiScanResultGate.SOURCE_GUEST_BACKGROUND, 1_000L);
        check(d.decision == WifiScanResultGate.DECISION_START, "guest request starts");
        check(!gate.onPlatformStartResult(d.request.id, false, 1_000L),
                "false is not accepted");
        check(d.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED,
                "false maps to START_FAILED");
        check(d.request.completionStatus != WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "false is not misreported as SYSTEM_THROTTLED");
        check(!gate.awaitingFresh(), "false return ends the active request");

        // System throttle is only a broadcast with updated=false while a request is active.
        WifiScanResultGate.RequestDecision d2 = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 2_000L);
        check(d2.decision == WifiScanResultGate.DECISION_START, "second request starts");
        check(gate.acceptBroadcast(2_100L, false, true, 5_000L, gate.beginRead())
                == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "SYSTEM_THROTTLED remains distinct on updated=false broadcast");
        check(d2.request.completionStatus == WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "system throttle recorded only for broadcast");

        System.out.println("WifiStartScanRejectedTest: ok (MOCK)");
    }
}