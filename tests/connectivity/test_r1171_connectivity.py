"""R117.1 offline connectivity suite.

Every test in this file is MOCK: it uses source contracts, pure Java helpers,
or host-replayed protocol state. None touches real Wi-Fi, Bluetooth, BLE or
cellular hardware. Hardware evidence requires DEV-A / DEV-B.
"""
import os
import shutil
import struct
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


def run_python_test(module, *tests):
    env = dict(os.environ)
    env["PYTHONPATH"] = str(ROOT / "tests" / "host") + os.pathsep + env.get("PYTHONPATH", "")
    names = [module] + list(tests)
    result = run([sys.executable, "-m", "unittest", *names], cwd=ROOT / "tests" / "host", env=env)
    if result.returncode != 0:
        raise AssertionError(result.stdout)


def run_java(classes, main_class):
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not javac or not java:
        raise unittest.SkipTest("javac/java unavailable")
    with tempfile.TemporaryDirectory() as tmp:
        result = run([javac, "--release", "8", "-Xlint:-options", "-d", tmp, *classes])
        if result.returncode != 0:
            raise AssertionError(result.stdout)
        result = run([java, "-cp", tmp, main_class])
        if result.returncode != 0:
            raise AssertionError(result.stdout)


class WiFiNetworkCallbackTest(unittest.TestCase):
    """MOCK: callback registration, teardown and scan-denied handling contracts."""
    def test_callbacks_and_denial_handling(self):
        src = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("onLinkPropertiesChanged", src)
        self.assertIn("onCapabilitiesChanged", src)
        self.assertIn("onLost", src)
        self.assertIn("unregisterReceiver", src)
        self.assertIn("SecurityException", src)
        self.assertIn("currentWifiInfo", src)
        self.assertIn("WifiLink.refresh();", read("app/src/dev/idroid/panel/NetworkLink.java"))


class NetworkCapabilitiesTest(unittest.TestCase):
    """MOCK: NetworkLink flag bits -> NetworkRoute media/functional/cost mapping."""
    def test_flags_contract(self):
        cxx = shutil.which("c++") or shutil.which("g++")
        if not cxx:
            raise unittest.SkipTest("C++ compiler unavailable")
        with tempfile.TemporaryDirectory() as tmp:
            binary = Path(tmp) / "networkroutetest"
            result = run([cxx, "-std=gnu++20", "-O2", "tests/host/networkroutetest.cpp", "-o", str(binary)])
            if result.returncode != 0:
                raise AssertionError(result.stdout)
            result = run([str(binary)])
            if result.returncode != 0:
                raise AssertionError(result.stdout)
            self.assertIn("networkroutetest: ok (MOCK)", result.stdout)
        self.assertIn("indexBits", read("app/src/dev/idroid/panel/NetworkLink.java"))


class DNSBridgeTest(unittest.TestCase):
    """MOCK: NetworkLink IPv4 network-dns publishing/withdrawal rules."""
    def test_network_dns_host_suite(self):
        run_python_test("test_network_dns.NetworkDnsTest")


class IPv4IPv6Test(unittest.TestCase):
    """MOCK: IPv4-only guest DNS is explicit; no AAAA is fabricated."""
    def test_ipv4_only_contract(self):
        dns = read("guest/dns/idroid-dns.c")
        self.assertIn("resolve4", dns)
        self.assertNotIn("resolve6", dns)
        self.assertNotIn("AAAA", dns)
        record = struct.pack("<4I", 0x0A000002, 0xFFFFFF00, 0x0A000001, 1)
        self.assertEqual(len(record), 16)
        addr, mask, gateway, flags = struct.unpack("<4I", record)
        self.assertEqual(addr, 0x0A000002)
        self.assertEqual(mask, 0xFFFFFF00)
        self.assertEqual(gateway, 0x0A000001)
        self.assertTrue(flags & 1)
        self.assertIn("(entry[3] & 1) != 0", read("kernel/bsd_if.cpp"))


class NetworkSwitchTest(unittest.TestCase):
    """MOCK: route metadata follows the active IPv4 source across a handover."""
    @staticmethod
    def _match(records, source):
        for addr, mask, gateway, flags in records:
            if addr == source:
                return {"addr": addr, "mask": mask, "gateway": gateway, "flags": flags}
        return {"addr": source, "published": False}

    def test_handover_does_not_borrow_other_source(self):
        wifi = (0x0A000002, 0xFFFFFF00, 0x0A000001, 4 | 32 | 2 | 1)
        cell = (0x0B000002, 0xFFFFFF00, 0x0B000001, 4 | 32 | 64 | 8 | 1)
        switched = self._match([wifi, cell], cell[0])
        self.assertEqual(switched["gateway"], cell[2])
        self.assertTrue(switched["flags"] & 8)
        missing = self._match([wifi], cell[0])
        self.assertFalse(missing.get("published", False))
        self.assertIn("if (entry[0] != route.addr) continue;", read("kernel/bsd_net.cpp"))


class NetworkRecoveryTest(unittest.TestCase):
    """MOCK: failed publication withdraws old DNS and recovers after repair."""
    def test_stale_files_withdraw_and_recover(self):
        run_python_test(
            "test_network_dns.NetworkDnsTest.test_failed_changes_withdraw_old_servers_and_recover",
            "test_network_dns.NetworkDnsTest.test_missing_and_changed_files_are_repaired",
            "test_network_dns.NetworkDnsTest.test_failed_multi_network_changes_withdraw_old_servers",
        )


class BluetoothStateTest(unittest.TestCase):
    """MOCK: virtual H4 controller only accepts the supported iPhone gate and never fakes a radio."""
    def test_controller_contract(self):
        src = read("kernel/bluetooth.cpp")
        self.assertIn('inline bool daemon(const char* path)', read("kernel/bluetooth.h"))
        self.assertIn('"/usr/sbin/bluetoothd"', read("kernel/bluetooth.h"))
        self.assertIn('"iPhone14,7"', src)
        self.assertIn('"24B156"', src)
        self.assertIn("open_endpoint", src)
        self.assertNotIn("rfkill", src)


class BluetoothDeviceDiscoveryTest(unittest.TestCase):
    """MOCK: pure Java discovery pacing and bond-window tests."""
    def test_discovery_java(self):
        run_java([
            "app/src/dev/idroid/panel/BluetoothDiscovery.java",
            "tests/android/BluetoothDiscoveryTest.java",
        ], "dev.idroid.panel.BluetoothDiscoveryTest")


class BLEGattStateTest(unittest.TestCase):
    """MOCK: pure Java GATT attribute encode/decode tests."""
    def test_gatt_attributes_java(self):
        run_java([
            "app/src/dev/idroid/panel/BluetoothAttributes.java",
            "tests/android/BluetoothAttributesTest.java",
        ], "dev.idroid.panel.BluetoothAttributesTest")


class BluetoothPermissionTest(unittest.TestCase):
    """MOCK: manifest declares only scoped Bluetooth/Wi-Fi permissions."""
    def test_manifest_permissions(self):
        manifest = read("app/AndroidManifest.xml")
        self.assertIn('android.permission.BLUETOOTH_SCAN"', manifest)
        self.assertIn('android:usesPermissionFlags="neverForLocation"', manifest)
        self.assertIn('android.permission.BLUETOOTH_CONNECT"', manifest)
        self.assertIn('android.permission.NEARBY_WIFI_DEVICES"', manifest)
        self.assertIn('android:maxSdkVersion="30"', manifest)
        self.assertNotIn('android.permission.BLUETOOTH_ADVERTISE', manifest)
        # R117.1.2.1: scan-only ACCESS_FINE_LOCATION is declared; COARSE stays absent.
        self.assertIn('android.permission.ACCESS_FINE_LOCATION', manifest)
        self.assertNotIn('android.permission.ACCESS_COARSE_LOCATION', manifest)
        # R117.1.2.3: CHANGE_WIFI_STATE is required by WifiManager.startScan().
        self.assertIn('android.permission.CHANGE_WIFI_STATE', manifest)
        self.assertNotIn('android.permission.ACCESS_BACKGROUND_LOCATION', manifest)


class CellularNetworkStateTest(unittest.TestCase):
    """MOCK: cellular availability/denial/absent-SIM/operator sanitization mapping."""
    def test_cellular_state_java(self):
        run_java([
            "app/src/dev/idroid/panel/CellularStatus.java",
            "tests/android/CellularNetworkStateTest.java",
        ], "dev.idroid.panel.CellularNetworkStateTest")


class CellularSignalMappingTest(unittest.TestCase):
    """MOCK: LTE/NR/NSA/3G/2G mapping with unavailable/unknown distinction."""
    def test_signal_mapping_java(self):
        run_java([
            "app/src/dev/idroid/panel/CellularStatus.java",
            "tests/android/CellularSignalMappingTest.java",
        ], "dev.idroid.panel.CellularSignalMappingTest")


class R119CellularStateTest(unittest.TestCase):
    """MOCK: R119 stale-field clearing, no-subscription, eSIM-only and wire timestamps."""
    def test_r119_cellular_java(self):
        run_java([
            "app/src/dev/idroid/panel/CellularStatus.java",
            "tests/android/R119CellularTest.java",
        ], "dev.idroid.panel.R119CellularTest")


class ConnectivityLifecycleTest(unittest.TestCase):
    """MOCK: replayed WifiLink callback session, refresh and guest restart isolation."""
    def test_wifi_link_session_replay(self):
        result = run([sys.executable, "-m", "unittest", "test_wifi_link"],
                     cwd=ROOT / "tests" / "host")
        if result.returncode != 0:
            raise AssertionError(result.stdout)


class ConnectivityIPCIntegrityTest(unittest.TestCase):
    """MOCK: Wi-Fi scan table/command protocol constants and hostlink server path."""
    def test_wifi_ipc_contract(self):
        link = read("app/src/dev/idroid/panel/WifiLink.java")
        hostlink = read("kernel/hostlink.cpp")
        wifi = read("kernel/wifi.cpp")
        self.assertIn("0x43574449", link)  # 'IDWC' command magic
        self.assertIn("SCAN_MAGIC", link)
        self.assertIn("serve_wifi_client", hostlink)
        self.assertIn("guest_off", wifi)
        self.assertNotIn("HostPrivilege", link)
        self.assertIn("WifiLink", read("app/src/dev/idroid/panel/Kernel.java"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
