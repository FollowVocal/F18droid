#!/usr/bin/env python3
"""R117.8 camera control static gates (host source checks, not device runtime)."""
import pathlib, unittest
ROOT = pathlib.Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/dev/idroid/panel"
class CameraControlStaticTest(unittest.TestCase):
    def source(self, name): return (SRC / name).read_text(encoding="utf-8")
    def test_01_pref_key_preserved(self):
        self.assertIn('ENABLED = "iphone_camera_enabled"', self.source("CameraLink.java"))
        self.assertIn("CameraLink.ENABLED", self.source("CameraControl.java"))
    def test_02_settings_writes_via_control(self):
        s = self.source("SettingsActivity.java")
        self.assertIn("CameraControl.setEnabled(this, checked)", s)
        self.assertIn("CameraControl.state(this)", s)
        self.assertIn("prefs.getBoolean(CameraLink.ENABLED, true)", s)
    def test_03_camera_link_listens_and_starts_gated(self):
        s = self.source("CameraLink.java")
        self.assertIn("registerOnSharedPreferenceChangeListener(prefListener)", s)
        self.assertIn("if (disabled) {\n                diag(\"camera-preview client reject reason=camera-disabled\");", s)
        self.assertIn('diag("camera-preview client mode=" + mode + " reject reason=camera-disabled")', s)
        self.assertIn("if (closed || paused || disabled || current != client || requestingPermission) return;", s)
        self.assertIn("if (closed || paused || disabled || current != client) return;", s)
    def test_04_still_and_encoder_gated(self):
        s = self.source("CameraLink.java")
        self.assertIn('if (disabled) diag("camera-still reject reason=camera-disabled")', s)
        self.assertIn("if (disabled || closed || paused)", s)
        self.assertIn("staleEncoders = new ArrayList<>(encoders)", s)
    def test_05_disable_releases_camera_and_reenable_reopens(self):
        s = self.source("CameraLink.java")
        block = s[s.index("private void applyEnabled"):s.index("boolean isDisabled()")]
        self.assertIn("releaseNow();", block)
        self.assertIn("disconnect(s);", block)
        self.assertIn("startWhenAllowed(client)", block)
        self.assertIn("unregisterOnSharedPreferenceChangeListener", s)
    def test_06_kernel_records_boot_provider(self):
        s = self.source("Kernel.java")
        self.assertIn("CameraControl.recordBoot(c, camera);", s)
        self.assertIn("plan.cameraPrep = camera ? () -> GuestFiles.prepareCamera(c, root) : null;", s)
    def test_07_no_system_process_kill_or_device_node_removal(self):
        s = self.source("CameraLink.java") + self.source("CameraControl.java")
        for bad in ("killProcess", "Process.killProcess", "Runtime.getRuntime().exec(\"kill", "rm -rf"):
            self.assertNotIn(bad, s)
    def test_08_audio_paths_untouched(self):
        s = self.source("CameraLink.java")
        # camera disable gate must not reference audio/mic link teardown
        block = s[s.index("private void applyEnabled"):s.index("boolean isDisabled()")]
        for bad in ("AudioLink", "MicLink", "AudioRecord", "AudioTrack"):
            self.assertNotIn(bad, block)
if __name__ == "__main__":
    unittest.main(verbosity=2)
