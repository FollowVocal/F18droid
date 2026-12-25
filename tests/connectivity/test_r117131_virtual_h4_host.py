"""R117.1.3.1 Virtual H4 minimal Host integration offline suite (MOCK).

All tests are offline: pure Java state machines, source contracts, and independent
javac checks. No APK is built, no Android radio is touched, and 22G100 H4 stays closed.
"""
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOCK = True

CLASSES = [
    "BluetoothLinkSocketPathTest",
    "BluetoothLinkPeerUidTest",
    "BluetoothLinkSocketLifecycleTest",
    "BluetoothLinkPHandshakeTest",
    "BluetoothLinkUnsupportedCommandTest",
    "BluetoothPowerPermissionStateTest",
    "BluetoothPowerAdapterStateTest",
    "BluetoothPowerLifecycleTest",
    "BluetoothPowerGuestOffTest",
    "BluetoothKernelArgumentTest",
    "Bluetooth22G100GateTest",
    "BluetoothInstallerQuickActionBTest",
    "BluetoothLegacyBridgeIsolationTest",
    "BluetoothNoH4InjectionTest",
    "BluetoothApi37CompileTest",
]


def read(rel):
    return (ROOT / rel).read_text(encoding="utf-8")


def run(cmd, cwd=None):
    return subprocess.run(cmd, cwd=cwd or ROOT, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


def run_java(sources, main_class, require_mock=True):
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
        if require_mock and f"{simple}: ok (MOCK)" not in result.stdout:
            raise AssertionError(result.stdout)


def run_new(name):
    run_java([
        "app/src/dev/idroid/panel/BluetoothLinkProtocol.java",
        "app/src/dev/idroid/panel/BluetoothPowerState.java",
        f"tests/android/{name}.java",
    ], f"dev.idroid.panel.{name}")


class R117131VirtualH4HostTest(unittest.TestCase):
    def test_link_socket_path(self):
        run_new("BluetoothLinkSocketPathTest")

    def test_link_peer_uid(self):
        run_new("BluetoothLinkPeerUidTest")

    def test_link_socket_lifecycle(self):
        run_new("BluetoothLinkSocketLifecycleTest")

    def test_link_p_handshake(self):
        run_new("BluetoothLinkPHandshakeTest")

    def test_link_unsupported_command(self):
        run_new("BluetoothLinkUnsupportedCommandTest")

    def test_power_permission_state(self):
        run_new("BluetoothPowerPermissionStateTest")

    def test_power_adapter_state(self):
        run_new("BluetoothPowerAdapterStateTest")

    def test_power_lifecycle(self):
        run_new("BluetoothPowerLifecycleTest")

    def test_power_guest_off(self):
        run_new("BluetoothPowerGuestOffTest")

    def test_kernel_argument(self):
        run_new("BluetoothKernelArgumentTest")

    def test_22g100_gate(self):
        run_new("Bluetooth22G100GateTest")

    def test_installer_quick_action_b(self):
        run_new("BluetoothInstallerQuickActionBTest")

    def test_legacy_bridge_isolation(self):
        run_new("BluetoothLegacyBridgeIsolationTest")

    def test_no_h4_injection(self):
        run_new("BluetoothNoH4InjectionTest")

    def test_api37_source_contract(self):
        run_new("BluetoothApi37CompileTest")

    def test_existing_bluetooth_state_tests(self):
        sources = [
            "app/src/dev/idroid/panel/BluetoothHostState.java",
            "app/src/dev/idroid/panel/BluetoothDiscovery.java",
            "app/src/dev/idroid/panel/BluetoothAttributes.java",
            "app/src/dev/idroid/panel/BluetoothLinkProtocol.java",
            "app/src/dev/idroid/panel/BluetoothPowerState.java",
            "tests/android/BluetoothHostBridgeTest.java",
            "tests/android/BluetoothLifecycleTest.java",
            "tests/android/BluetoothDiscoveryTest.java",
            "tests/android/BluetoothAttributesTest.java",
        ]
        for name in ["BluetoothHostBridgeTest", "BluetoothLifecycleTest",
                     "BluetoothDiscoveryTest", "BluetoothAttributesTest"]:
            run_java(sources, f"dev.idroid.panel.{name}", require_mock=False)

    def test_manifest_permissions_and_target(self):
        manifest = read("app/AndroidManifest.xml")
        self.assertIn('android:minSdkVersion="26" android:targetSdkVersion="33"', manifest)
        self.assertNotIn("android.permission.BLUETOOTH_ADVERTISE", manifest)
        self.assertIn('android:name="android.permission.BLUETOOTH_SCAN"', manifest)
        self.assertIn('android:name="android.permission.BLUETOOTH_CONNECT"', manifest)
        self.assertEqual(manifest.count("android.permission.ACCESS_FINE_LOCATION"), 1)
        self.assertIn("android:usesPermissionFlags=\"neverForLocation\"", manifest)
        build = read("scripts/build-apk.sh")
        self.assertIn('JAR="$SDK/platforms/android-36/android.jar"', build)

    def test_android36_and_api37_compile(self):
        javac = shutil.which("javac")
        if not javac:
            raise unittest.SkipTest("javac unavailable")
        sdk_root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        sdk = Path(sdk_root) / "platforms" if sdk_root else Path.home() / "Library/Android/sdk/platforms"
        jars = [sdk / "android-36/android.jar", sdk / "android-37.0/android.jar"]
        if not all(jar.exists() for jar in jars):
            raise unittest.SkipTest("android-36/android-37 jars unavailable")
        # Generate only a temporary R identifier stub: no resource linking, no APK.
        text = "\n".join(p.read_text(encoding="utf-8")
                         for p in sorted((ROOT / "app/src").rglob("*.java")))
        names = sorted(set(re.findall(r"\bR\.([a-zA-Z0-9_]+)\.([a-zA-Z0-9_]+)", text)))
        nested = {}
        for kind, name in names:
            nested.setdefault(kind, set()).add(name)
        stub = ["package dev.idroid.panel;", "public final class R {"]
        for kind, fields in sorted(nested.items()):
            stub.append(f"  public static final class {kind} {{")
            for field in sorted(fields):
                stub.append(f"    public static final int {field} = 0;")
            stub.append("  }")
        stub.append("}")
        for jar in jars:
            with tempfile.TemporaryDirectory() as tmp:
                rjava = Path(tmp) / "R.java"
                rjava.write_text("\n".join(stub), encoding="utf-8")
                srcs = [str(p) for p in (ROOT / "app/src").rglob("*.java")] + [str(rjava)]
                result = run([javac, "--release", "8", "-Xlint:-options", "-cp", str(jar),
                              "-d", tmp, *srcs])
                if result.returncode != 0:
                    raise AssertionError(f"{jar.name}: {result.stdout}")

    def test_host_bluetoothtest_compile(self):
        if platform.system() == "Darwin":
            raise unittest.SkipTest("signals.h layout is Linux; run host test on Linux")
        cxx = shutil.which("c++") or shutil.which("clang++") or shutil.which("g++")
        if not cxx:
            raise unittest.SkipTest("C++ compiler unavailable")
        with tempfile.TemporaryDirectory() as tmp:
            binary = Path(tmp) / "bluetoothtest"
            result = run([cxx, "-std=c++17", "-O2", "-pthread",
                          "tests/host/bluetoothtest.cpp", "-o", str(binary)])
            if result.returncode != 0:
                raise AssertionError(result.stdout)

    def test_host_bluetoothtest_run(self):
        if platform.system() == "Darwin":
            raise unittest.SkipTest("macOS lacks AF_UNIX SOCK_SEQPACKET; run on Linux")
        cxx = shutil.which("c++") or shutil.which("clang++") or shutil.which("g++")
        if not cxx:
            raise unittest.SkipTest("C++ compiler unavailable")
        with tempfile.TemporaryDirectory() as tmp:
            binary = Path(tmp) / "bluetoothtest"
            result = run([cxx, "-std=c++17", "-O2", "-pthread",
                          "tests/host/bluetoothtest.cpp", "-o", str(binary)])
            if result.returncode != 0:
                raise AssertionError(result.stdout)
            result = run([str(binary)])
            if result.returncode != 0 or "bluetoothtest: ok" not in result.stdout:
                raise AssertionError(result.stdout)


if __name__ == "__main__":
    unittest.main()
