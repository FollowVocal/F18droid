# SPDX-License-Identifier: GPL-3.0-or-later
"""R117.1.2.3 Wi-Fi scan permission completion offline suite (MOCK).

All checks are MOCK: pure Java policy/gate tests and source-contract assertions.
No Android runtime, real scan, radio, ADB, root/Shizuku or hardware is used.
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


def run_java(test_name, extra_sources):
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not javac or not java:
        raise unittest.SkipTest("javac/java unavailable")
    sources = list(extra_sources) + [f"tests/android/{test_name}.java"]
    with tempfile.TemporaryDirectory() as tmp:
        result = run([javac, "--release", "8", "-Xlint:-options", "-d", tmp, *sources])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        result = run([java, "-cp", tmp, f"dev.idroid.panel.{test_name}"])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        if f"{test_name}: ok (MOCK)" not in result.stdout:
            raise AssertionError(result.stdout)


class WifiChangeStateManifestTest(unittest.TestCase):
    """MOCK: Manifest declares CHANGE_WIFI_STATE and never requests it at runtime."""

    def test_manifest_java(self):
        run_java("WifiChangeStateManifestTest", [
            "app/src/dev/idroid/panel/WifiScanPolicy.java",
            "app/src/dev/idroid/panel/ConnectivityPermissionPolicy.java",
        ])

    def test_manifest_and_policy_contracts(self):
        manifest = read("app/AndroidManifest.xml")
        for token in ('android.permission.CHANGE_WIFI_STATE"',
                      'android.permission.ACCESS_WIFI_STATE"',
                      'android.permission.ACCESS_FINE_LOCATION"',
                      'android.permission.NEARBY_WIFI_DEVICES"',
                      'android:usesPermissionFlags="neverForLocation"'):
            self.assertIn(token, manifest)
        for forbidden in ("ACCESS_BACKGROUND_LOCATION", "ACCESS_COARSE_LOCATION",
                          "android.permission.BLUETOOTH_ADVERTISE",
                          "moe.shizuku.manager.permission"):
            self.assertNotIn(forbidden, manifest)
        policy = read("app/src/dev/idroid/panel/ConnectivityPermissionPolicy.java")
        forbidden = policy.split("static String[] forbidden()", 1)[1].split("};", 1)[0]
        self.assertNotIn("CHANGE_WIFI_STATE", forbidden)
        self.assertIn("moe.shizuku.manager.permission", forbidden)
        self.assertIn("ACCESS_COARSE_LOCATION", forbidden)
        self.assertIn("ACCESS_BACKGROUND_LOCATION", forbidden)
        self.assertIn("BLUETOOTH_ADVERTISE", forbidden)
        self.assertNotIn("requestPermissions", policy)


class WifiScanPolicyManifestPermissionTest(unittest.TestCase):
    """MOCK: missing CHANGE_WIFI_STATE is a config error, never READY."""

    def test_policy_java(self):
        run_java("WifiScanPolicyManifestPermissionTest", [
            "app/src/dev/idroid/panel/WifiScanPolicy.java",
        ])

    def test_policy_source_contracts(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("PackageManager", wifi)
        self.assertIn("hasInstallPermission(c, WifiScanPolicy.CHANGE_WIFI_STATE)", wifi)
        self.assertIn("WifiScanPolicy.evaluate(sdk, nearby, fine, locationServicesEnabled(c),", wifi)
        self.assertIn("changeWifi, wifiService, hadScanPermission", wifi)
        self.assertIn("CHANGE_WIFI_STATE_MISSING", wifi)
        self.assertIn("WIFI_SERVICE_UNAVAILABLE", wifi)
        self.assertIn("PERMISSION_REVOKED", wifi)
        self.assertNotIn("requestPermissions", wifi)


class WifiStartScanSecurityExceptionTest(unittest.TestCase):
    """MOCK: SecurityException has complete logs and correct classification."""

    def test_security_exception_java(self):
        run_java("WifiStartScanSecurityExceptionTest", [
            "app/src/dev/idroid/panel/WifiScanResultGate.java",
        ])

    def test_log_fields_and_categories(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        for token in ("SCAN_START_ACCEPTED", "SCAN_START_REJECTED",
                      "SCAN_START_SECURITY_EXCEPTION", "SCAN_PERMISSION_MISSING",
                      "SCAN_SYSTEM_THROTTLED", "SCAN_RESULT_FRESH",
                      "SCAN_RESULT_CACHE", "SCAN_RESULT_STALE"):
            self.assertIn(token, wifi)
        for field in ("requestId=", "source=", "requestAtMs=", "dispatchAtMs=",
                      "baselineTimestampMs=", "resultGeneration=",
                      "startScanReturn=", "exceptionType=", "exceptionMessage=",
                      "completionStatus="):
            self.assertIn(field, wifi)
        self.assertIn("error.getClass().getName()", wifi)
        self.assertIn("safeExceptionMessage(error)", wifi)
        self.assertNotIn("password", wifi.lower())
        self.assertNotIn("passwd", wifi.lower())


class WifiStartScanRejectedTest(unittest.TestCase):
    """MOCK: startScan false is START_FAILED, not SYSTEM_THROTTLED."""

    def test_rejected_java(self):
        run_java("WifiStartScanRejectedTest", [
            "app/src/dev/idroid/panel/WifiScanResultGate.java",
        ])

    def test_rejected_source_contracts(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        method = wifi.split("private int startScan(int source)", 1)[1].split(
                "private List<ScanResult> readCurrentScanResults", 1)[0]
        self.assertIn("SCAN_START_REJECTED", method)
        self.assertIn("SCAN_START_ACCEPTED", method)
        self.assertIn('logScanStartResult("SCAN_START_REJECTED"', method)
        self.assertIn('"false", null, d.request.completionStatus', method)
        self.assertIn('lastScanStatus = "unavailable"', method)
        self.assertNotIn('lastScanStatus = "system_throttled"', method)
        # System throttling remains exclusive to the updated=false broadcast outcome.
        broadcast = wifi.split("private void onScanResultsAvailable", 1)[1].split(
                "private void publishScanTable", 1)[0]
        self.assertIn("RESULT_THROTTLED", broadcast)
        self.assertIn('lastScanStatus = "system_throttled"', broadcast)


class WifiPermissionStateMappingTest(unittest.TestCase):
    """MOCK: all scan permission states map distinctly; base networking stays intact."""

    def test_mapping_java(self):
        run_java("WifiPermissionStateMappingTest", [
            "app/src/dev/idroid/panel/WifiScanPolicy.java",
        ])

    def test_ui_config_error_and_base_network(self):
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("SCAN_CONFIG_ERROR", activity)
        self.assertIn("CHANGE_WIFI_STATE_MISSING", activity)
        self.assertIn("connectivity_wifi_scan_change_wifi_missing", activity)
        for locale in ("values", "values-zh", "values-ja", "values-b+zh+Hant"):
            strings = read(f"app/res/{locale}/strings_connectivity.xml")
            self.assertIn('name="connectivity_wifi_scan_change_wifi_missing"', strings)
        # Base Wi-Fi state and Guest Internet/DNS publishing must not depend on scan state.
        publish = wifi.split("private void publish()", 1)[1].split(
                "private static byte mapScanCapabilities", 1)[0]
        self.assertNotIn("scanState", publish)
        self.assertNotIn("canScan", publish)
        self.assertIn("isWifiEnabled", publish)
        self.assertIn("clearScanTableForPermission", wifi)
        self.assertIn("permissionChanged(Context c)", wifi)


if __name__ == "__main__":
    unittest.main()