"""R117.1.2.4 Wi-Fi scan budget, foreground priority and cache policy (MOCK).

Every check is MOCK/offline: pure Java state-machine tests and source/resource
contracts. No DEV-B, Android runtime, radio or real scan is touched.
"""
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOCK = True

JAVA_TESTS = [
    "WifiForegroundPriorityTest",
    "WifiGuestBackgroundBudgetTest",
    "WifiForegroundQuotaReservationTest",
    "WifiUserScanCacheBypassTest",
    "WifiGuestScanPauseResumeTest",
    "WifiSystemThrottleRecoveryTest",
    "WifiUserRetryBudgetTest",
    "WifiScanRequestLifecycleTest",
    "WifiScanBudgetGenerationTest",
    "WifiScanCoalescingRegressionTest",
    "WifiExternalBroadcastAttributionTest",
    "WifiScanCacheAgeDisplayTest",
]


def read(rel):
    return (ROOT / rel).read_text(encoding="utf-8")


def run(cmd, cwd=None):
    return subprocess.run(cmd, cwd=cwd or ROOT, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


def run_java(test_class):
    sources = [
        "app/src/dev/idroid/panel/WifiScanResultGate.java",
        f"tests/android/{test_class}.java",
    ]
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not javac or not java:
        raise unittest.SkipTest("javac/java unavailable")
    with tempfile.TemporaryDirectory() as tmp:
        result = run([javac, "--release", "8", "-Xlint:-options", "-d", tmp, *sources])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        result = run([java, "-cp", tmp, "dev.idroid.panel." + test_class])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        if f"{test_class}: ok (MOCK)" not in result.stdout:
            raise AssertionError(result.stdout)


class WifiBudgetJavaMockTests(unittest.TestCase):
    """MOCK: one method per required R117.1.2.4 Java test class."""

    def test_01_foreground_priority(self):
        run_java("WifiForegroundPriorityTest")

    def test_02_guest_background_budget(self):
        run_java("WifiGuestBackgroundBudgetTest")

    def test_03_foreground_quota_reservation(self):
        run_java("WifiForegroundQuotaReservationTest")

    def test_04_user_scan_cache_bypass(self):
        run_java("WifiUserScanCacheBypassTest")

    def test_05_guest_scan_pause_resume(self):
        run_java("WifiGuestScanPauseResumeTest")

    def test_06_system_throttle_recovery(self):
        run_java("WifiSystemThrottleRecoveryTest")

    def test_07_user_retry_budget(self):
        run_java("WifiUserRetryBudgetTest")

    def test_08_scan_request_lifecycle(self):
        run_java("WifiScanRequestLifecycleTest")

    def test_09_scan_budget_generation(self):
        run_java("WifiScanBudgetGenerationTest")

    def test_10_scan_coalescing_regression(self):
        run_java("WifiScanCoalescingRegressionTest")

    def test_11_external_broadcast_attribution(self):
        run_java("WifiExternalBroadcastAttributionTest")

    def test_12_scan_cache_age_display(self):
        run_java("WifiScanCacheAgeDisplayTest")


class WifiBudgetSourceContract(unittest.TestCase):
    """MOCK: production defaults, logging categories and lifecycle hooks."""

    def test_gate_production_policy(self):
        gate = read("app/src/dev/idroid/panel/WifiScanResultGate.java")
        for token in (
            "DEFAULT_USER_FRESH_REUSE_MS = 0L",
            "DEFAULT_GUEST_MIN_INTERVAL_MS = 120_000L",
            "DEFAULT_FOREGROUND_GUARD_MS = 30_000L",
            "DEFAULT_BUDGET_WINDOW_MS = 120_000L",
            "DEFAULT_FOREGROUND_BUDGET = 4",
            "DEFAULT_FOREGROUND_RESERVED_SLOTS = 2",
            "DEFAULT_MAX_BACKGROUND_PER_WINDOW = 1",
            "DEFAULT_MAX_USER_RETRIES = 1",
            "DECISION_LOCAL_BUDGET_DEFERRED",
            "DECISION_RETRY_EXHAUSTED",
            "RESULT_LOCAL_BUDGET_DEFERRED",
            "RESULT_RETRY_EXHAUSTED",
            "setForegroundVisible",
            "foreground_slots_reserved",
            "FRESH_SOURCE_EXTERNAL",
            "retryOfId",
        ):
            self.assertIn(token, gate)
        # Production no-arg constructor must opt into foreground-first scheduling.
        self.assertIn("DEFAULT_RETRY_WINDOW_MS, true);", gate)

    def test_wifilink_logging_and_actions(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        for token in (
            "SCAN_LOCAL_BUDGET_DEFERRED",
            "SCAN_RETRY_EXHAUSTED",
            "SCAN_IDWS_PUBLISHED",
            "SCAN_RESULT_TIMEOUT",
            "SCAN_START_ACCEPTED",
            "SCAN_START_REJECTED",
            "SCAN_START_SECURITY_EXCEPTION",
            "SCAN_PERMISSION_MISSING",
            "SCAN_RESULT_FRESH",
            "SCAN_RESULT_CACHE",
            "SCAN_RESULT_STALE",
            "SCAN_SYSTEM_THROTTLED",
            "newestTimestampUs=",
            "unit=elapsedRealtimeUs",
            "cacheAgeMs=",
            "attribution=",
            "retryAttempt=",
            "retryOfId=",
            "setForegroundVisible",
            "lastScanUpdatedAtWallMs",
            "scanResultCount",
        ):
            self.assertIn(token, wifi)
        method = wifi.split("private int startScan(int source)", 1)[1] \
            .split("private List<ScanResult> readCurrentScanResults", 1)[0]
        self.assertIn('lastScanStatus = "unavailable"', method)
        self.assertNotIn('lastScanStatus = "system_throttled"', method)
        self.assertIn('"false", null, d.request.completionStatus', method)
        # IDWS/IDWC binary layout constants stay untouched.
        self.assertIn("SCAN_ENTRY_BYTES = 564", wifi)
        self.assertIn("MAX_SCAN_RESULTS = 64", wifi)
        self.assertIn("COMMAND_BYTES = 16", wifi)
        self.assertIn("ByteBuffer.allocate(88)", wifi)

    def test_ui_status_and_lifecycle(self):
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        for token in (
            "scanStatusDetails",
            "failureReasonLabel",
            "waiting_quota",
            "retry_exhausted",
            "connectivity_wifi_scan_status_scanning",
            "connectivity_wifi_scan_status_cached",
            "connectivity_wifi_scan_status_system_throttled",
            "connectivity_wifi_scan_waiting_quota",
            "connectivity_wifi_scan_retry_exhausted",
            "connectivity_wifi_scan_last_updated",
            "connectivity_wifi_scan_cache_age",
            "connectivity_wifi_scan_result_count",
            "setForegroundVisible(true)",
            "setForegroundVisible(false)",
        ):
            self.assertIn(token, activity)

    def test_four_locales_have_status_keys(self):
        keys = (
            "connectivity_wifi_scan_status_title",
            "connectivity_wifi_scan_waiting_quota",
            "connectivity_wifi_scan_retry_exhausted",
            "connectivity_wifi_scan_status_scanning",
            "connectivity_wifi_scan_status_system_throttled",
            "connectivity_wifi_scan_status_limited",
            "connectivity_wifi_scan_status_cached",
            "connectivity_wifi_scan_status_complete",
            "connectivity_wifi_scan_status_idle",
            "connectivity_wifi_scan_failed_reason",
            "connectivity_wifi_scan_failure_start_rejected",
            "connectivity_wifi_scan_failure_timeout",
            "connectivity_wifi_scan_last_updated",
            "connectivity_wifi_scan_never_updated",
            "connectivity_wifi_scan_cache_age",
            "connectivity_wifi_scan_result_count",
        )
        locale_maps = {}
        for locale in ("values", "values-zh", "values-b+zh+Hant", "values-ja"):
            tree = ET.parse(ROOT / "app/res" / locale / "strings_connectivity.xml")
            items = {e.attrib["name"]: e.text or "" for e in tree.getroot().findall("string")}
            for key in keys:
                self.assertIn(key, items, f"{locale} missing {key}")
                self.assertTrue(items[key].strip(), f"{locale} empty {key}")
            locale_maps[locale] = items
        base_keys = set(locale_maps["values"].keys())
        for locale, items in locale_maps.items():
            self.assertEqual(base_keys, set(items.keys()), f"{locale} key set differs")

    def test_version_and_permissions(self):
        props = read("app/preview.properties")
        for token in (
            "APPLICATION_ID=org.f18droid.panel.preview",
            "VERSION_CODE=1213",
            "VERSION_NAME=0.1.117.5-preview",
            "APK_NAME=F18droid-v0.1.117.5-preview.apk",
        ):
            self.assertIn(token, props)
        manifest = read("app/AndroidManifest.xml")
        for token in (
            'android.permission.CHANGE_WIFI_STATE"',
            'android.permission.ACCESS_FINE_LOCATION"',
            'android.permission.NEARBY_WIFI_DEVICES"',
            'android:usesPermissionFlags="neverForLocation"',
        ):
            self.assertIn(token, manifest)
        for forbidden in (
            "ACCESS_BACKGROUND_LOCATION",
            "ACCESS_COARSE_LOCATION",
            "moe.shizuku.manager.permission",
            'android.permission.BLUETOOTH_ADVERTISE"',
        ):
            self.assertNotIn(forbidden, manifest)


if __name__ == "__main__":
    unittest.main()