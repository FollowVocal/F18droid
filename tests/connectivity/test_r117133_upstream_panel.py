"""R117.1.3.3 Upstream Bluetooth Panel integration offline suite (MOCK).

Every test in this suite compiles and runs real Java against the pure protocol /
profile / discovery state machines, plus source contracts for Android integration.
No APK is built, no Android radio is started, and no result is DEVICE_VERIFIED.
"""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOCK = True

COMMON_SOURCES = [
    "app/src/dev/idroid/panel/BluetoothPanelProtocol.java",
    "app/src/dev/idroid/panel/BluetoothDiscovery.java",
    "app/src/dev/idroid/panel/BluetoothLinkProtocol.java",
    "app/src/dev/idroid/panel/BluetoothPowerState.java",
    "app/src/dev/idroid/panel/BluetoothHostState.java",
    "app/src/dev/idroid/panel/BluetoothBuildProfileRules.java",
    "app/src/dev/idroid/panel/BluetoothRuntimeRules.java",
]

PANEL_TESTS = [
    "BluetoothPanelPowerTest",
    "BluetoothPanelInquiryTest",
    "BluetoothPanelVisibilityTest",
    "BluetoothPanelClassicSelectionTest",
    "BluetoothPanelGattRequestTest",
    "BluetoothPanelIapListenerTest",
    "BluetoothPanelBondedFeedbackTest",
    "BluetoothPanelSerialFeedbackTest",
    "BluetoothPanelLinkKeyResumeTest",
    "BluetoothPanelPairingApprovalTest",
    "BluetoothPanelPairingReadyTest",
    "BluetoothPanelVisibilityDoneTest",
    "BluetoothPanelSilentLeScanTest",
    "BluetoothPanelRecordLengthTest",
    "BluetoothPanelUnknownMessageTest",
    "BluetoothPanelPeerUidTest",
    "BluetoothPanelGenerationTest",
    "BluetoothPanelDisconnectTest",
    "BluetoothPanelAdapterOffTest",
    "BluetoothPanelPermissionRevocationTest",
    "BluetoothPanelNoFakeSuccessTest",
    "BluetoothPanelBuildGateTest",
    "BluetoothPanel22G100DisabledTest",
    "BluetoothPanelLegacyBridgeIsolationTest",
]


def run(cmd, cwd=None):
    return subprocess.run(cmd, cwd=cwd or ROOT, text=True,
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
        if "DEVICE_VERIFIED" in result.stdout:
            raise AssertionError("MOCK test must not claim DEVICE_VERIFIED")


def run_panel(name):
    run_java(COMMON_SOURCES + [f"tests/android/{name}.java"],
             f"dev.idroid.panel.{name}")


class R117133UpstreamPanelTest(unittest.TestCase):
    def test_all_panel_classes_exist(self):
        for name in PANEL_TESTS:
            path = ROOT / "tests/android" / f"{name}.java"
            self.assertTrue(path.exists(), name)
            self.assertIn("ok (MOCK)", path.read_text(encoding="utf-8"))
            self.assertNotIn("DEVICE_VERIFIED", path.read_text(encoding="utf-8"))

    def test_panel_power(self):
        run_panel("BluetoothPanelPowerTest")

    def test_panel_inquiry(self):
        run_panel("BluetoothPanelInquiryTest")

    def test_panel_visibility(self):
        run_panel("BluetoothPanelVisibilityTest")

    def test_panel_classic_selection(self):
        run_panel("BluetoothPanelClassicSelectionTest")

    def test_panel_gatt_request(self):
        run_panel("BluetoothPanelGattRequestTest")

    def test_panel_iap_listener(self):
        run_panel("BluetoothPanelIapListenerTest")

    def test_panel_bonded_feedback(self):
        run_panel("BluetoothPanelBondedFeedbackTest")

    def test_panel_serial_feedback(self):
        run_panel("BluetoothPanelSerialFeedbackTest")

    def test_panel_link_key_resume(self):
        run_panel("BluetoothPanelLinkKeyResumeTest")

    def test_panel_pairing_approval(self):
        run_panel("BluetoothPanelPairingApprovalTest")

    def test_panel_pairing_ready(self):
        run_panel("BluetoothPanelPairingReadyTest")

    def test_panel_visibility_done(self):
        run_panel("BluetoothPanelVisibilityDoneTest")

    def test_panel_silent_le_scan(self):
        run_panel("BluetoothPanelSilentLeScanTest")

    def test_panel_record_length(self):
        run_panel("BluetoothPanelRecordLengthTest")

    def test_panel_unknown_message(self):
        run_panel("BluetoothPanelUnknownMessageTest")

    def test_panel_peer_uid(self):
        run_panel("BluetoothPanelPeerUidTest")

    def test_panel_generation(self):
        run_panel("BluetoothPanelGenerationTest")

    def test_panel_disconnect(self):
        run_panel("BluetoothPanelDisconnectTest")

    def test_panel_adapter_off(self):
        run_panel("BluetoothPanelAdapterOffTest")

    def test_panel_permission_revocation(self):
        run_panel("BluetoothPanelPermissionRevocationTest")

    def test_panel_no_fake_success(self):
        run_panel("BluetoothPanelNoFakeSuccessTest")

    def test_panel_build_gate(self):
        run_panel("BluetoothPanelBuildGateTest")

    def test_panel_22g100_disabled(self):
        run_panel("BluetoothPanel22G100DisabledTest")

    def test_panel_legacy_bridge_isolation(self):
        run_panel("BluetoothPanelLegacyBridgeIsolationTest")


if __name__ == "__main__":
    unittest.main()