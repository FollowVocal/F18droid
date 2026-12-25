#!/usr/bin/env python3
"""R117.8 settings UI simplification and navigation static tests (HOST STATIC)."""
import pathlib, re, unittest
ROOT = pathlib.Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/dev/idroid/panel/SettingsActivity.java"
RES = ROOT / "app/res"
class R1178SettingsUiTest(unittest.TestCase):
    def setUp(self):
        self.src = SRC.read_text(encoding="utf-8")
    def xml(self, folder):
        out = {}
        for p in (RES / folder).glob("*.xml"):
            out.update(dict(re.findall(r'<string name="([^"]+)">(.*?)</string>', p.read_text(encoding="utf-8"), re.S)))
        return out
    def test_01_storage_entry_in_main(self):
        main = self.src[self.src.index("private void main()"):self.src.index("private void devicePage()")]
        self.assertIn("R.string.settings_storage", main)
        self.assertIn("StorageActivity.class", main)
    def test_02_log_management_entry(self):
        adv = self.src[self.src.index("private void advancedPage()"):self.src.index("private void chooseRefreshMode")]
        self.assertIn("R.string.settings_log_management", adv)
        self.assertIn("LogCenterActivity.class", adv)
    def test_03_simplified_text_no_verbose_phrases(self):
        en = self.xml("values")
        for old in ("Takes effect the next time iOS starts", "Display the real-time rendering frame rate",
                    "Use the anime character with the F18 hairpin", "Turn off to reduce memory and GPU use"):
            joined = "\n".join(en.values())
            self.assertNotIn(old, joined)
        self.assertLess(len(en["settings_camera_detail"]), 70)
        self.assertLess(len(en["settings_ios_fps_detail"]), 60)
    def test_04_new_keys_translated(self):
        en, zh, hant = self.xml("values"), self.xml("values-zh"), self.xml("values-b+zh+Hant")
        for k in ("settings_storage", "settings_storage_summary", "settings_log_management", "settings_log_management_detail"):
            self.assertIn(k, en); self.assertTrue(zh.get(k)); self.assertTrue(hant.get(k))
            self.assertNotEqual(en[k], zh[k]); self.assertNotEqual(en[k], hant[k])
    def test_05_mic_dialog_uses_shared_builder(self):
        self.assertNotIn("new AlertDialog.Builder", self.src)
        self.assertIn("Dialogs.builder(this)", self.src)
    def test_06_old_keys_preserved(self):
        # Simplification must not drop valid feature controls.
        for key in ("settings_camera", "settings_camera_gallery_sync", "settings_microphone",
                    "settings_ios_fps", "settings_anime_icon", "settings_light_green", "settings_logs"):
            self.assertIn(key, self.src)
    def test_07_navigation_counts_preserved(self):
        main = self.src[self.src.index("private void main()"):self.src.index("private void devicePage()")]
        self.assertEqual(len(re.findall(r"go\(Page\.", main)), 6)
if __name__ == "__main__":
    unittest.main(verbosity=2)
