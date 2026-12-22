"""R117.1.1 connectivity completion offline suite (MOCK).

All ten classes are MOCK: pure Java state machines, source-contract checks, host test
replays and the stateless guest C reader. None touches real Wi-Fi, Bluetooth, BLE,
GATT, cellular hardware or a device radio. Hardware evidence requires DEV-A/DEV-B.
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


def compile_cellular_cli(tmp):
    cc = shutil.which("cc") or shutil.which("clang") or shutil.which("gcc")
    if not cc:
        raise unittest.SkipTest("C compiler unavailable")
    binary = Path(tmp) / "idroid-cellular-status"
    result = run([cc, "-std=c11", "-Wall", "-Wextra", "-O2",
                  "guest/connectivity/cellular_state.c",
                  "guest/connectivity/idroid-cellular-status.c",
                  "-o", str(binary)])
    if result.returncode != 0:
        raise AssertionError(result.stdout)
    return binary


READY = """version=1
available=true
permission=granted
sim_selection=default_data
sim_slots=2
sim=ready
service=in_service
rat=5g
signal=3
roaming=false
operator=Carrier
transport=cellular
internet=up
"""

AMBIGUOUS = """version=1
available=false
permission=granted
sim_selection=ambiguous
sim_slots=2
sim=unavailable
service=unavailable
rat=unavailable
signal=unavailable
roaming=unavailable
operator=unavailable
transport=unavailable
internet=down
"""

DENIED = """version=1
available=false
permission=denied
sim=unavailable
service=unavailable
rat=unavailable
signal=unavailable
roaming=unavailable
operator=unavailable
transport=unavailable
internet=unavailable
"""


class ConnectivityPermissionFlowTest(unittest.TestCase):
    """MOCK: pure permission policy + manifest/UI no-auto-request contracts."""
    def test_policy(self):
        run_java([
            "app/src/dev/idroid/panel/ConnectivityPermissionPolicy.java",
            "tests/android/ConnectivityPermissionFlowTest.java",
        ], "dev.idroid.panel.ConnectivityPermissionFlowTest")

    def test_ui_and_manifest_contracts(self):
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        manifest = read("app/AndroidManifest.xml")
        self.assertIn("shouldShowRequestPermissionRationale", activity)
        self.assertIn("OPEN_SETTINGS", activity)
        self.assertIn("onRequestPermissionsResult", activity)
        self.assertIn("CellularLink.permissionChanged(this)", activity)
        self.assertIn("BluetoothHostBridge.permissionChanged(this)", activity)
        self.assertIn("if (!canScan(app)) return;", wifi)
        self.assertIn("SCAN_NEED_PERMISSION", wifi)
        self.assertIn("requestScan(Context c)", wifi)
        self.assertIn("neverForLocation", manifest)
        # R117.1.2.1: FINE location is required for real Wi-Fi scan results even on target 33+.
        self.assertIn("android.permission.ACCESS_FINE_LOCATION", manifest)
        self.assertNotIn("android.permission.ACCESS_COARSE_LOCATION", manifest)
        self.assertNotIn("android.permission.BLUETOOTH_ADVERTISE", manifest)
        # R117.1.2.3: CHANGE_WIFI_STATE is required by WifiManager.startScan().
        self.assertIn("android.permission.CHANGE_WIFI_STATE", manifest)
        self.assertNotIn("android.permission.ACCESS_BACKGROUND_LOCATION", manifest)
        self.assertNotIn("moe.shizuku.manager.permission", manifest)
        self.assertIn("ConnectivityActivity", manifest)
        strings = read("app/res/values/strings_connectivity.xml")
        for key in ("permission_wifi_rationale", "permission_bt_scan_rationale",
                    "permission_bt_connect_rationale", "permission_phone_rationale",
                    "permission_allow", "connectivity_wifi_scan",
                    "permission_wifi_scan_title", "permission_wifi_scan_rationale"):
            self.assertIn(f'name="{key}"', strings)


class BluetoothHostBridgeTest(unittest.TestCase):
    """MOCK: pure host-state plus minimal Android bridge source contracts."""
    def test_state(self):
        run_java([
            "app/src/dev/idroid/panel/BluetoothHostState.java",
            "tests/android/BluetoothHostBridgeTest.java",
        ], "dev.idroid.panel.BluetoothHostBridgeTest")

    def test_bridge_contracts(self):
        src = read("app/src/dev/idroid/panel/BluetoothHostBridge.java")
        for token in ("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "getBondedDevices",
                      "startDiscovery", "getBluetoothLeScanner", "createBond",
                      "connectGatt", "permissionChanged", "stopScan"):
            self.assertIn(token, src)
        self.assertNotIn("carPlayBluetooth", src)
        self.assertNotIn("Manifest.permission.BLUETOOTH_ADVERTISE", src)
        self.assertNotIn("BluetoothAudio", src)


class BluetoothPairingTest(unittest.TestCase):
    """MOCK: pairing state transitions without bonding hardware or discoverability."""
    def test_pairing(self):
        run_java([
            "app/src/dev/idroid/panel/BluetoothHostState.java",
            "tests/android/BluetoothPairingTest.java",
        ], "dev.idroid.panel.BluetoothPairingTest")

    def test_pairing_does_not_request_discoverable(self):
        src = read("app/src/dev/idroid/panel/BluetoothHostBridge.java")
        self.assertIn("device.createBond()", src)
        self.assertNotIn("ACTION_REQUEST_DISCOVERABLE", src)
        self.assertNotIn("Manifest.permission.BLUETOOTH_ADVERTISE", src)


class BluetoothGattClientTest(unittest.TestCase):
    """MOCK: GATT state flow and API 36 byte[] callback adapters without a BLE radio."""
    def test_gatt_state(self):
        run_java([
            "app/src/dev/idroid/panel/BluetoothHostState.java",
            "tests/android/BluetoothGattClientTest.java",
        ], "dev.idroid.panel.BluetoothGattClientTest")

    def test_gatt_api_contracts(self):
        src = read("app/src/dev/idroid/panel/BluetoothGattClient.java")
        for token in ("onConnectionStateChange", "discoverServices", "onServicesDiscovered",
                      "onCharacteristicRead", "onCharacteristicChanged", "onDescriptorRead",
                      "writeCharacteristic", "readCharacteristic", "writeDescriptor",
                      "readDescriptor", "setCharacteristicNotification",
                      "BluetoothStatusCodes.SUCCESS", "BluetoothDevice.TRANSPORT_LE"):
            self.assertIn(token, src)
        self.assertIn("byte[] value, int status", src)
        self.assertNotIn("carPlayBluetooth", src)
        self.assertNotIn("BluetoothAudio", src)


class BluetoothLifecycleTest(unittest.TestCase):
    """MOCK: permission revocation/adapter-off lifecycle clears scans and GATT state."""
    def test_lifecycle_state(self):
        run_java([
            "app/src/dev/idroid/panel/BluetoothHostState.java",
            "tests/android/BluetoothLifecycleTest.java",
        ], "dev.idroid.panel.BluetoothLifecycleTest")

    def test_permission_revocation_contract(self):
        bridge = read("app/src/dev/idroid/panel/BluetoothHostBridge.java")
        activity = read("app/src/dev/idroid/panel/ConnectivityActivity.java")
        self.assertIn("if (!permitted(c))", bridge)
        self.assertIn("BluetoothGattClient.disconnectCurrent();", bridge)
        self.assertIn("BluetoothHostBridge.stopScan();", activity)
        self.assertIn("BluetoothHostBridge.permissionChanged(this)", activity)


class BluetoothH4IntegrationTest(unittest.TestCase):
    """MOCK: virtual H4 compile/launch-chain wiring stays gated to the verified target."""
    def test_kernel_wiring_chain(self):
        cmake = read("CMakeLists.txt")
        main = read("kernel/main.cpp")
        proc = read("kernel/proc.cpp")
        bsd = read("kernel/bsd.cpp")
        sysctl = read("kernel/bsd_sysctl.cpp")
        iokit = read("kernel/iokit.cpp")
        bt = read("kernel/bluetooth.cpp")
        hdr = read("kernel/bluetooth.h")
        self.assertIn("kernel/bluetooth.cpp", cmake)
        self.assertIn("--bluetooth-socket", main)
        self.assertIn("bluetooth::supported(model.machine, model.os_build, bluetooth::socket_path)", main)
        self.assertIn('"BT_HCI_TRANSPORT="', main)
        self.assertIn("bluetooth::kTransport", proc)
        self.assertIn("bluetooth::daemon(gpath)", proc)
        self.assertIn("bluetooth::kCommands", bsd)
        self.assertIn("bluetooth::kEvents", bsd)
        self.assertIn("bluetooth::open_endpoint(commands, lflags)", bsd)
        self.assertIn("(commands ? O_WRONLY : O_RDONLY)", bsd)
        self.assertIn("kern.idroid.bluetooth", sysctl)
        self.assertIn("!bluetooth::socket_path", sysctl)
        self.assertIn("AppleOLYHAL", iokit)
        self.assertIn("AppleBluetoothModule", iokit)
        self.assertIn("AppleConvergedIPCOLYBTControl", iokit)
        self.assertIn("/dev/idroid-hci-in", hdr)
        self.assertIn("/dev/idroid-hci-out", hdr)
        self.assertIn('"24B156"', bt)
        # Current target is 22G100: the verified gate deliberately keeps H4 inactive.
        device = read("app/src/dev/idroid/panel/Device.java")
        self.assertIn('"22G100"', device)
        self.assertFalse((ROOT / "kernel/bluetooth_audio.h").exists(),
                         "Bluetooth audio belongs to R117.3 and must not be wired")

    def test_no_hid_rewrite(self):
        for rel in ("kernel/bsd.cpp",):
            src = read(rel)
            self.assertNotIn("bluetooth::open_endpoint(commands, lflags)) { // hid", src)
        self.assertFalse((ROOT / "kernel/bluetooth_hid.cpp").exists(),
                         "Bluetooth bridge must not replace HID formats")


class CellularGuestConsumerTest(unittest.TestCase):
    """MOCK: guest C parser consumes the read-only snapshot and never invents values."""
    def test_guest_cli_fixtures(self):
        with tempfile.TemporaryDirectory() as tmp:
            binary = compile_cellular_cli(tmp)
            state = Path(tmp) / "cellular-state"
            state.write_text(READY, encoding="utf-8")
            result = run([str(binary), str(state)])
            self.assertEqual(result.returncode, 0, result.stdout)
            for line in ("sim=ready", "service=in_service", "rat=5g", "signal=3",
                         "roaming=false", "operator=Carrier", "internet=up",
                         "sim_selection=default_data", "sim_slots=2"):
                self.assertIn(line, result.stdout)

            result = run([str(binary), str(Path(tmp) / "missing")])
            self.assertEqual(result.returncode, 1)
            self.assertIn("sim=unavailable", result.stdout)
            self.assertIn("operator=unavailable", result.stdout)

            state.write_text(AMBIGUOUS, encoding="utf-8")
            result = run([str(binary), str(state)])
            self.assertEqual(result.returncode, 1)
            self.assertIn("sim_selection=ambiguous", result.stdout)
            self.assertIn("sim=unavailable", result.stdout)

            state.write_text("version=0\nsim=ready\n", encoding="utf-8")
            result = run([str(binary), str(state)])
            self.assertEqual(result.returncode, 1)
            self.assertIn("sim=unavailable", result.stdout)

    def test_guest_mirror_contract(self):
        link = read("app/src/dev/idroid/panel/CellularLink.java")
        self.assertIn('"root"),\n                "private/var/idroid/cellular-state"', link)
        self.assertIn("cellular_state_parse", read("guest/connectivity/cellular_state.c"))


class CellularPermissionFlowTest(unittest.TestCase):
    """MOCK: READ_PHONE_STATE denial, dual-SIM selection and status mapping."""
    def test_mapping(self):
        run_java([
            "app/src/dev/idroid/panel/CellularStatus.java",
            "tests/android/CellularPermissionFlowTest.java",
        ], "dev.idroid.panel.CellularPermissionFlowTest")

    def test_host_consumer_contracts(self):
        link = read("app/src/dev/idroid/panel/CellularLink.java")
        for token in ("READ_PHONE_STATE", "permissionChanged", "getActiveSubscriptionInfoList",
                      "getDefaultDataSubscriptionId", '"ambiguous"', "createForSubscriptionId",
                      "guestFile", "snapshot(simState, serviceStateValue"):
            self.assertIn(token, link)
        self.assertNotIn("requestPermissions", link)
        self.assertNotIn("setPreferredDataSubscription", link)
        self.assertNotIn("setRadioPower", link)
        self.assertIn("CellularLink.permissionChanged(this)", read(
            "app/src/dev/idroid/panel/ConnectivityActivity.java"))


class NetworkSwitchRecoveryTest(unittest.TestCase):
    """MOCK: Wi-Fi/cellular route + DNS replay; IPv6 stays explicitly not implemented."""
    def test_network_dns_and_recovery(self):
        run_python_test("test_network_dns.NetworkDnsTest")

    def test_route_switch_and_ipv6_audit(self):
        network_link = read("app/src/dev/idroid/panel/NetworkLink.java")
        wifi_link = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("WifiLink.refresh();", network_link)
        self.assertIn("CellularLink.refresh();", network_link)
        for token in ("onAvailable", "onLost", "onLinkPropertiesChanged", "onCapabilitiesChanged"):
            self.assertIn(token, wifi_link)
        self.assertIn("if (entry[0] != route.addr) continue;", read("kernel/bsd_net.cpp"))
        dns = read("guest/dns/idroid-dns.c")
        self.assertIn("resolve4", dns)
        self.assertNotIn("resolve6", dns)
        self.assertNotIn("AAAA", dns)
        self.assertNotIn("resolve6", dns)
        self.assertNotIn("AAAA", dns)


class GuestConnectivityRestartTest(unittest.TestCase):
    """MOCK: guest reader is stateless; after restart it re-reads changed/removed snapshots."""
    def test_restart_rereads_snapshot(self):
        with tempfile.TemporaryDirectory() as tmp:
            binary = compile_cellular_cli(tmp)
            state = Path(tmp) / "cellular-state"
            state.write_text(READY, encoding="utf-8")
            first = run([str(binary), str(state)])
            self.assertEqual(first.returncode, 0)
            self.assertIn("rat=5g", first.stdout)

            # Simulate a Guest restart: a fresh process sees the current file, not cached state.
            state.write_text(DENIED, encoding="utf-8")
            second = run([str(binary), str(state)])
            self.assertEqual(second.returncode, 1)
            self.assertIn("permission=denied", second.stdout)
            self.assertIn("sim=unavailable", second.stdout)

            state.unlink()
            third = run([str(binary), str(state)])
            self.assertEqual(third.returncode, 1)
            self.assertIn("sim=unavailable", third.stdout)

    def test_link_restart_contracts(self):
        wifi = read("app/src/dev/idroid/panel/WifiLink.java")
        cellular = read("app/src/dev/idroid/panel/CellularLink.java")
        self.assertIn("static void start(Context c)", wifi)
        self.assertIn("static void stop()", wifi)
        self.assertIn("static void poke()", wifi)
        self.assertIn("static synchronized void start(Context context, File home)", cellular)
        self.assertIn("static synchronized void permissionChanged(Context context)", cellular)


if __name__ == "__main__":
    unittest.main()