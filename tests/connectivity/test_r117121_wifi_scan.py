"""R117.1.2.1 Wi-Fi scan permission compatibility offline suite (MOCK).

All checks are MOCK: pure Java policy/state-machine tests and source-contract
assertions. No Android runtime, radio, real scan, or hardware is accessed here.
"""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOCK = True


def read(rel):
    return (ROOT / rel).read_text(encoding="utf-8")


def run(cmd, cwd=None, env=None):
    return subprocess.run(cmd, cwd=cwd or ROOT, env=env, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


def run_java(sources, main_class):
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not javac or not java:
        raise unittest.SkipTest("javac/java unavailable")
    with tempfile.TemporaryDirectory() as tmp:
        result = run([javac, "--release", "8", "-Xlint:-options", "-d", tmp, *sources])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        result = run([java, "-cp", tmp, main_class])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        simple = main_class.rsplit(".", 1)[-1]
        if f"{simple}: ok (MOCK)" not in result.stdout:
            raise AssertionError(result.stdout)


def run_python_test(module, *tests):
    env = dict(os.environ)
    env["PYTHONPATH"] = str(ROOT / "tests" / "host") + os.pathsep + env.get("PYTHONPATH", "")
    result = run([sys.executable, "-m", "unittest", module, *tests],
                 cwd=ROOT / "tests" / "host", env=env)
    if result.returncode != 0:
        raise AssertionError(result.stdout)


class WifiScanFineLocationPermissionTest(unittest.TestCase):
    """MOCK: permission matrix for API 37, 33-36, 31-32, 30 and below."""
    def test_matrix(self):
        run_java([
            "app/src/dev/idroid/panel/WifiScanPolicy.java",
            "tests/android/WifiScanFineLocationPermissionTest.java",
        ], "dev.idroid.panel.WifiScanFineLocationPermissionTest")

    def test_manifest_declares_two_tiers(self):
        manifest = read("app/AndroidManifest.xml")
        self.assertIn('android.permission.NEARBY_WIFI_DEVICES"', manifest)
        self.assertIn('android:usesPermissionFlags="neverForLocation"', manifest)
        self.assertIn('android.permission.ACCESS_FINE_LOCATION"', manifest)
        self.assertNotIn("ACCESS_FINE_LOCATION\" android:maxSdkVersion", manifest,
                         "target 37 also needs FINE for scan APIs")
        self.assertNotIn("android.permission.ACCESS_COARSE_LOCATION", manifest)
        self.assertNotIn("android.permission.ACCESS_BACKGROUND_LOCATION", manifest)


class WifiScanServiceEnabledTest(unittest.TestCase):
    """MOCK: system location-services switch is distinct from permission grant."""
    def test_service_state(self):
        run_java([
            "app/src/dev/idroid/panel/WifiScanPolicy.java",
            "tests/android/WifiScanServiceEnabledTest.java",
        ], "dev.idroid.panel.WifiScanServiceEnabledTest")

    def test_location_service_contract(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("LocationManager", wifi)
        self.assertIn("isLocationEnabled", wifi)
        self.assertIn("Settings.Secure.LOCATION_MODE", wifi)
        self.assertIn("LOCATION_SERVICES_OFF", wifi)
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        self.assertIn("showLocationOffDialog", activity)
        self.assertIn("ACTION_LOCATION_SOURCE_SETTINGS", activity)


class WifiScanResultFreshnessTest(unittest.TestCase):
    """MOCK: broadcast + ScanResult.timestamp freshness; cache never shown as new."""
    def test_freshness_gate(self):
        run_java([
            "app/src/dev/idroid/panel/WifiScanResultGate.java",
            "tests/android/WifiScanResultFreshnessTest.java",
        ], "dev.idroid.panel.WifiScanResultFreshnessTest")

    def test_broadcast_and_timestamp_contract(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("SCAN_RESULTS_AVAILABLE_ACTION", wifi)
        self.assertIn("EXTRA_RESULTS_UPDATED", wifi)
        self.assertIn(".timestamp", wifi)
        self.assertIn("RESULT_CACHE", wifi)
        self.assertIn("RESULT_EMPTY_FRESH", wifi)
        self.assertIn("lastScanStatus = \"stale\"", wifi)
        self.assertIn("scanTimeout", wifi)
        self.assertIn("postDelayed(scanTimeout", wifi)
        self.assertIn("SecurityException", wifi)
        # SSID sanitization and honest BSSID handling: no fabricated scan BSSID.
        self.assertIn("sr.SSID.replace('\\n', ' ').replace('\\r', ' ')", wifi)
        self.assertIn('"<unknown ssid>"', wifi)
        self.assertIn("parseMac(sr.BSSID) == null", wifi)
        self.assertIn("b.put(bssid, 0, 6);", wifi)
        scan_publish = wifi.split("private void publishScanTable", 1)[1]
        self.assertNotIn("FALLBACK_BSSID", scan_publish)


class WifiScanThrottlingTest(unittest.TestCase):
    """MOCK: local request cooldown and throttled broadcasts."""
    def test_throttle_gate(self):
        run_java([
            "app/src/dev/idroid/panel/WifiScanResultGate.java",
            "tests/android/WifiScanThrottlingTest.java",
        ], "dev.idroid.panel.WifiScanThrottlingTest")

    def test_throttle_and_host_replay(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("scanGate.request(", wifi)
        self.assertIn("SCAN_THROTTLED", wifi)
        gate = read("app/src/dev/idroid/panel/WifiScanResultGate.java")
        self.assertIn("withinThrottle", gate)
        self.assertIn("DEFAULT_MIN_INTERVAL_MS", gate)
        run_python_test("test_wifi_link.WifiLinkTest")


class WifiScanPermissionRevocationTest(unittest.TestCase):
    """MOCK: revocation clears scan-only access while base connectivity stays."""
    def test_revocation_state(self):
        run_java([
            "app/src/dev/idroid/panel/WifiScanPolicy.java",
            "app/src/dev/idroid/panel/WifiScanResultGate.java",
            "tests/android/WifiScanPermissionRevocationTest.java",
        ], "dev.idroid.panel.WifiScanPermissionRevocationTest")

    def test_runtime_and_ui_contracts(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        policy = read("app/src/dev/idroid/panel/ConnectivityPermissionPolicy.java")
        # Never ask for location at startup/Guest start; only from explicit Scan action.
        self.assertNotIn("requestPermissions", activity.split("protected void onCreate", 1)[1]
                         .split("protected void onResume", 1)[0])
        self.assertIn("WIFI_NEARBY", policy)
        self.assertIn("WIFI_SCAN_LOCATION", policy)
        self.assertNotIn("WIFI_SCAN =", policy)
        self.assertIn("permissionChanged(this)", activity)
        self.assertIn("static void permissionChanged(Context c)", wifi)
        self.assertIn("clearScanTableForPermission", wifi)
        self.assertIn("if (!canScan(app)) return;", wifi)
        # The only runtime permission request path is the explicit scan rationale flow.
        self.assertEqual(activity.count("requestPermissions(missing, REQ_WIFI)"), 1)
        self.assertIn("shouldShowRequestPermissionRationale", activity)
        self.assertIn("pendingScan", activity)
        self.assertIn("setOnCancelListener", activity)
        before_user_scan = activity.split("private void askScanPermissions", 1)[1]
        self.assertIn("permission_wifi_scan_rationale", before_user_scan)
        self.assertIn("openAppSettings", before_user_scan)
        # Strings explain the two tiers and privacy limits.
        strings = read("app/res/values/strings_connectivity.xml")
        for key in ("connectivity_wifi_privacy_note", "permission_wifi_scan_title",
                    "permission_wifi_scan_rationale", "permission_wifi_scan_service_off",
                    "connectivity_wifi_scan_need_fine", "connectivity_wifi_scan_throttled",
                    "connectivity_wifi_scan_location_off"):
            self.assertIn(f'name="{key}"', strings)
        self.assertIn("startScan()", strings)
        self.assertIn("getScanResults()", strings)
        # No permission request in WifiLink itself; it only checks state.
        self.assertNotIn("requestPermissions", wifi)


if __name__ == "__main__":
    unittest.main()