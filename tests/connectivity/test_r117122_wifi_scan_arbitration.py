# SPDX-License-Identifier: GPL-3.0-or-later
"""R117.1.2.2 upstream-aligned Wi-Fi scan arbitration offline suite (MOCK).

All checks are MOCK: pure Java state-machine tests and source-contract assertions.
No Android runtime, real scan, radio, ADB command, root/Shizuku or hardware is used.
"""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOCK = True


def read(rel):
    return (ROOT / rel).read_text(encoding="utf-8")


def run(cmd, cwd=None):
    return subprocess.run(cmd, cwd=cwd or ROOT, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


def run_java(test_name):
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not javac or not java:
        raise unittest.SkipTest("javac/java unavailable")
    sources = [
        "app/src/dev/idroid/panel/WifiScanPolicy.java",
        "app/src/dev/idroid/panel/WifiScanResultGate.java",
        f"tests/android/{test_name}.java",
    ]
    with tempfile.TemporaryDirectory() as tmp:
        result = run([javac, "--release", "8", "-Xlint:-options", "-d", tmp, *sources])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        result = run([java, "-cp", tmp, f"dev.idroid.panel.{test_name}"])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        if f"{test_name}: ok (MOCK)" not in result.stdout:
            raise AssertionError(result.stdout)


def require_in(text, token, label):
    if token not in text:
        raise AssertionError(f"{label}: missing {token!r}")


def require_not_in(text, token, label):
    if token in text:
        raise AssertionError(f"{label}: unexpected {token!r}")


class WifiScanSourceContracts(unittest.TestCase):
    """MOCK: source-level contracts for arbitration, wire formats and permissions."""

    def test_arbitration_source_contracts(self):
        gate = read("app/src/dev/idroid/panel/WifiScanResultGate.java")
        for token in ("SOURCE_GUEST_BACKGROUND", "SOURCE_USER_FOREGROUND",
                      "DECISION_USER_THROTTLED", "DECISION_COALESCE",
                      "DECISION_REUSE_CACHE", "DECISION_DEFER_BACKGROUND",
                      "RESULT_SYSTEM_THROTTLED", "RESULT_LOCAL_THROTTLED",
                      "RESULT_STALE_IGNORED", "RESULT_CACHE_REUSED",
                      "RESULT_START_FAILED", "requestHistory", "acceptPublication",
                      "invalidateForPermission", "shutdown"):
            require_in(gate, token, "gate")
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        for token in ("startScan(WifiScanResultGate.SOURCE_USER_FOREGROUND)",
                      "startScan(WifiScanResultGate.SOURCE_GUEST_BACKGROUND)",
                      "scanGate.request(source, now)",
                      "scanGate.acceptPublication(generation)",
                      "scanGate.invalidateForPermission", "scanGate.shutdown",
                      "scanGate.beginRead()", 'lastScanStatus = "system_throttled"'):
            require_in(wifi, token, "WifiLink")
        for token in ("HostPrivilege", "getPrivilegedWifiScanResults", "moe.shizuku",
                      "Runtime.getRuntime", "su -c", "adb shell"):
            require_not_in(wifi, token, "WifiLink")

    def test_ui_and_permission_contracts(self):
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        for token in ("SCAN_COALESCED", "SCAN_REUSED_CACHE",
                      "connectivity_wifi_scan_system_throttled",
                      "connectivity_wifi_scan_reused_cache",
                      "WifiLink.cachedResultAgeSeconds()"):
            require_in(activity, token, "ConnectivityActivity")
        manifest = read("app/AndroidManifest.xml")
        for token in ('android.permission.NEARBY_WIFI_DEVICES"',
                      'android:usesPermissionFlags="neverForLocation"',
                      'android.permission.ACCESS_FINE_LOCATION"',
                      'android.permission.CHANGE_WIFI_STATE"'):
            require_in(manifest, token, "manifest")
        for token in ("ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION",
                      "moe.shizuku.manager.permission",
                      "android.permission.BLUETOOTH_ADVERTISE"):
            require_not_in(manifest, token, "manifest")
        for locale in ("values", "values-zh", "values-ja", "values-b+zh+Hant"):
            strings = read(f"app/res/{locale}/strings_connectivity.xml")
            for key in ("connectivity_wifi_scan_coalesced",
                        "connectivity_wifi_scan_reused_cache",
                        "connectivity_wifi_scan_reused_cache_unknown",
                        "connectivity_wifi_scan_stale",
                        "connectivity_wifi_scan_system_throttled"):
                require_in(strings, f'name="{key}"', locale)

    def test_kernel_wire_and_debounce_contracts(self):
        header = read("kernel/wifi.h")
        for token in ("static_assert(sizeof(Report) == 84)",
                      "static_assert(sizeof(ScanEntry) == 564)",
                      "static_assert(sizeof(Command) == 16)",
                      "kReportMagic = 0x46574449", "kScanMagic = 0x53574449",
                      "kCommandMagic = 0x43574449", "kCmdScan = 1"):
            require_in(header, token, "wifi.h")
        cpp = read("kernel/wifi.cpp")
        for token in ("case 10:   // SCAN_REQ",
                      "case 86: { // SCAN_REQ_MULTIPLE",
                      "kEvtScanDone", "has_active_scans",
                      "now_ms - g_shared->last_scan_cmd_ms >= 4000",
                      "enqueue_command_locked(kCmdScan)"):
            require_in(cpp, token, "wifi.cpp")
        link = read("kernel/hostlink.cpp")
        for token in ("wifi::kScanMagic", "wifi::report_scans",
                      "wifi::next_command", "wifi::cmd_generation"):
            require_in(link, token, "hostlink.cpp")

    def test_no_privileged_scan_or_system_throttle_tampering(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        require_not_in(wifi, "getPrivilegedWifiScanResults", "WifiLink")
        require_not_in(wifi, "HostPrivilege", "WifiLink")
        for rel in ("scripts/build.sh", "scripts/build-apk.sh", "app/preview.properties"):
            text = read(rel)
            require_not_in(text, "settings put", rel)
            require_not_in(text, "wifi_scan_throttle", rel)
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        require_not_in(activity, "settings put", "ConnectivityActivity")
        require_not_in(activity, "WifiManager.startScan", "ConnectivityActivity")


class WifiScanRequestArbitrationTest(unittest.TestCase):
    """MOCK: Guest every-6s scan must not starve the user foreground click."""
    def test_request_arbitration(self):
        run_java("WifiScanRequestArbitrationTest")

    def test_source_contracts(self):
        WifiScanSourceContracts("test_arbitration_source_contracts").test_arbitration_source_contracts()


class WifiGuestBackgroundScanTest(unittest.TestCase):
    """MOCK: Guest background reuse/defer and independent guest cooldown."""
    def test_guest_background(self):
        run_java("WifiGuestBackgroundScanTest")


class WifiUserForegroundScanTest(unittest.TestCase):
    """MOCK: User foreground cooldown, cache reuse window and system throttle."""
    def test_user_foreground(self):
        run_java("WifiUserForegroundScanTest")


class WifiScanPriorityTest(unittest.TestCase):
    """MOCK: User priority over guest, one active task, shared real result."""
    def test_priority(self):
        run_java("WifiScanPriorityTest")


class WifiScanCoalescingTest(unittest.TestCase):
    """MOCK: Repeat taps, simultaneous guest/user requests and failed coalesced start."""
    def test_coalescing(self):
        run_java("WifiScanCoalescingTest")


class WifiScanGenerationTest(unittest.TestCase):
    """MOCK: Generation serialisation and stale snapshot rejection."""
    def test_generation(self):
        run_java("WifiScanGenerationTest")


class WifiScanStalePublicationTest(unittest.TestCase):
    """MOCK: Cached Android tables are never published as fresh scan results."""
    def test_stale_publication(self):
        run_java("WifiScanStalePublicationTest")


class WifiScanThrottleRecoveryTest(unittest.TestCase):
    """MOCK: SYSTEM_THROTTLED distinct from local throttle and recovery after limit."""
    def test_throttle_recovery(self):
        run_java("WifiScanThrottleRecoveryTest")


class WifiScanPermissionRevocationTest(unittest.TestCase):
    """MOCK: Permission revocation cancels pending requests and clears scan table."""
    def test_permission_revocation(self):
        run_java("WifiScanPermissionRevocationTest")


class WifiScanLifecycleTest(unittest.TestCase):
    """MOCK: Timeout, guest-stop independence, shutdown and no-op safety."""
    def test_lifecycle(self):
        run_java("WifiScanLifecycleTest")

    def test_ui_and_kernel_contracts(self):
        WifiScanSourceContracts("test_ui_and_permission_contracts").test_ui_and_permission_contracts()
        WifiScanSourceContracts("test_kernel_wire_and_debounce_contracts").test_kernel_wire_and_debounce_contracts()
        WifiScanSourceContracts("test_no_privileged_scan_or_system_throttle_tampering").test_no_privileged_scan_or_system_throttle_tampering()


if __name__ == "__main__":
    unittest.main()
