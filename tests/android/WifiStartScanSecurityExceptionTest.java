// SPDX-License-Identifier: GPL-3.0-or-later
// MOCK: pure offline SecurityException classification test; no Android runtime or radio.
package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class WifiStartScanSecurityExceptionTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        String wifi = new String(Files.readAllBytes(
                Paths.get("app/src/dev/idroid/panel/WifiLink.java")), StandardCharsets.UTF_8);
        check(wifi.contains("catch (SecurityException e)"),
                "startScan catches SecurityException explicitly");
        check(wifi.contains("SCAN_START_SECURITY_EXCEPTION"),
                "SecurityException has a distinct log category");
        check(wifi.contains("startScanReturn="), "logs startScan return value");
        check(wifi.contains("exceptionType="), "logs exception type");
        check(wifi.contains("exceptionMessage="), "logs exception message");
        check(wifi.contains("completionStatus="), "logs completion status");
        check(wifi.contains("scanGate.onPlatformStartResult(requestId, false, dispatchAtMs)"),
                "SecurityException completes the request as failed");
        check(wifi.contains("lastScanStatus = \"permission\""),
                "SecurityException sets permission status");
        check(wifi.contains("return SCAN_NEED_PERMISSION"),
                "SecurityException returns permission result");
        check(!wifi.contains("HostPrivilege"), "no privileged backend");

        // Gate classification: a failed platform start is START_FAILED, never system throttle.
        WifiScanResultGate gate = new WifiScanResultGate(10_000L, 5_000L, 30_000L, 10_000L);
        WifiScanResultGate.RequestDecision d = gate.request(
                WifiScanResultGate.SOURCE_USER_FOREGROUND, 1_000L);
        check(d.decision == WifiScanResultGate.DECISION_START, "request starts");
        check(!gate.onPlatformStartResult(d.request.id, false, 1_000L),
                "failed platform result is not accepted");
        check(d.request.completionStatus == WifiScanResultGate.RESULT_START_FAILED,
                "completion is START_FAILED");
        check(d.request.completionStatus != WifiScanResultGate.RESULT_SYSTEM_THROTTLED,
                "permission failure is not SYSTEM_THROTTLED");
        check(d.request.completionStatus != WifiScanResultGate.RESULT_LOCAL_THROTTLED,
                "permission failure is not LOCAL_THROTTLED");
        check(!gate.awaitingFresh(), "failed start leaves no active request");

        System.out.println("WifiStartScanSecurityExceptionTest: ok (MOCK)");
    }
}