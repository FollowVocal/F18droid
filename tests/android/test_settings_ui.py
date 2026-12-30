# SPDX-License-Identifier: GPL-3.0-or-later
"""No-device tests for the R116.10 Settings UI refresh, run against the real app sources and resources."""

import hashlib
import re
import subprocess
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/dev/idroid/panel"
RES = ROOT / "app/res"
FROZEN = "cfbc6fa75e6a924f59610c23afa9255c38f1e2a9"

# SHA-256 of protected baseline files that this UI-only change must not modify.
# PanelLink.java is handled separately below: F3 is explicitly authorized to add
# connectionGeneration, and any other PanelLink revision is still rejected.
FROZEN_HASHES = {
    "Gpu.java": "1af93ecb2f894314bdbaf5a0b64b84c0badc3eabb15553956434ca59e04fbd66",
    "GpuInitPolicy.java": "dfc5d394eb6c67c46683b2b0a702985afd12cc5e4fa95c0394000b0fcadedd1e",
    "FpsOverlay.java": "7ebd9a6c798dc5d75fe4bddd63d62a93204fa856a65917b2c53f3fdc82a7062e",
    "PanelLink.java": "df06fe5456cc9c9ddc330b5998cc65ce6fe60e4154f6db71cef0212e9ea97744",
    "PanelOutbox.java": "705931006584e26a511c42369df20054bd4df8947aafb05152338bc0b7828159",
}

# Exact revision produced by F3 (f3b0c99f): adds volatile connectionGeneration,
# generation(), and increments on connect/disconnect. No other PanelLink change
# is permitted by test_11.
F3_AUTHORIZED_PANEL_LINK_SHA256 = "74b99a7ce501f6cd001be249f598f0b48d02e67ee7404685583af6fbbf4080b3"

# gpu/env.sh has one explicitly integrated opt-in privacy change (b8a1ffe8:
# IDROID_PRIVACY_BUILD=1 path remapping). Only the frozen 1197 revision or that
# exact revision is permitted; every other file under gpu/ must stay frozen.
FROZEN_GPU_ENV_SHA256 = "fb7a4a428afd784328a8de78b0308bdb110df454c7afd132fe1cb8f48c828f10"
PRIVACY_BUILD_GPU_ENV_SHA256 = "e4b297b92ea9d923f9d052d1ad2fab4c6650ac180a60e587af2e9f96e683607d"


def read(name):
    return (SRC / name).read_text(encoding="utf-8")


def xml(path):
    return ET.parse(path).getroot()


def strings(folder):
    """name -> (kind, text, format_arguments_signature) for string resources."""
    out = {}
    for path in sorted((RES / folder).glob("*.xml")):
        root = xml(path)
        for node in root:
            if node.tag not in ("string", "string-array", "plurals"):
                continue
            name = node.get("name")
            if not name:
                continue
            text = "".join(node.itertext())
            out[name] = (path.name, text)
    return out


def formats(text):
    return sorted(set(re.findall(r"%(?:(\d+)\$)?[sdb]", text)))


def assert_literal(test, source, name, value):
    pattern = rf'\b{re.escape(name)}\s*=\s*"{re.escape(value)}"'
    test.assertRegex(source, pattern, f"{name} must remain {value}")


class SettingsUiTest(unittest.TestCase):
    def test_01_category_navigation(self):
        s = read("SettingsActivity.java")
        self.assertRegex(s, r"enum Page\s*\{\s*MAIN,\s*DEVICE,\s*DISPLAY,\s*CONTROLS,\s*DESKTOP,\s*ADVANCED,\s*ABOUT,\s*LICENSES,\s*TEXT\s*\}")
        for page, method, title in [
            ("DEVICE", "devicePage", "settings_device"),
            ("DISPLAY", "displayPage", "settings_cat_display"),
            ("CONTROLS", "controlsPage", "settings_cat_controls"),
            ("DESKTOP", "desktopPage", "settings_cat_desktop"),
            ("ADVANCED", "advancedPage", "settings_cat_advanced"),
            ("ABOUT", "about", "settings_about"),
        ]:
            self.assertIn(f"case {page}: {method}(); break;", s)
            self.assertIn(f"go(Page.{page})", s)
            self.assertTrue(re.search(rf"private void {method}\(\) \{{.*?title\.setText\(R\.string\.{title}\)", s, re.S), f"{method} title")
        self.assertIn("title.setText(R.string.settings_title)", s)
        # Main page only lists categories, not the full flat settings list.
        main = s[s.index("private void main()"):s.index("private void devicePage()")]
        self.assertEqual(main.count("go(Page."), 6)
        for key in ("settings_device", "settings_cat_display", "settings_cat_controls",
                    "settings_cat_desktop", "settings_cat_advanced", "settings_about"):
            self.assertIn(f"R.string.{key}", main)
        # Every existing F18 setting still has an entry somewhere in SettingsActivity.
        for key in ("settings_delete_system", "ipa_pick", "share_install", "ipa_history", "net_check",
                    "settings_service_manager", "phone_zoom", "phone_quality", "settings_refresh",
                    "settings_ios_fps", "panel_brightness_follow", "settings_turnip_mode",
                    "settings_gpu_driver", "settings_nav_bar", "settings_pip", "nav_title",
                    "nav_button", "settings_camera", "clip_title", "settings_touch_diag",
                    "settings_input_log_export", "settings_anime_icon", "settings_light_green",
                    "settings_logs", "diag_title", "exit_title", "crashes_title", "settings_licenses"):
            self.assertIn(f"R.string.{key}", s, key)

    def test_02_preference_key_compatibility(self):
        checks = [
            ("Ui.java", "PREFS", "panel"),
            ("Ui.java", "THEME_LIGHT_GREEN", "theme_light_green"),
            ("Ui.java", "ANIME_ICON", "anime_icon"),
            ("Ui.java", "SHOW_IOS_FPS", "show_ios_fps"),
            ("FpsOverlay.java", "POS_X", "ios_fps_x"),
            ("FpsOverlay.java", "POS_Y", "ios_fps_y"),
            ("QuickButton.java", "ENABLED", "quick-actions-button"),
            ("QuickButton.java", "RIGHT", "quick-actions-right"),
            ("QuickButton.java", "HEIGHT", "quick-actions-height"),
            ("CameraLink.java", "ENABLED", "iphone_camera_enabled"),
            ("MainActivity.java", "NAV_BAR", "navigation-bar"),
            ("MainActivity.java", "PIP", "picture-in-picture"),
            ("Gpu.java", "PREF", "turnip_mode"),
            ("Gpu.java", "PREF", "refresh_mode"),
            ("Gpu.java", "LEGACY_CAP_60", "cap-60hz"),
            ("PhoneDisplay.java", "PREFS", "phone-display"),
            ("PhoneDisplay.java", "WIDTH", "points"),
            ("PhoneDisplay.java", "SCALE", "scale"),
            ("PhoneDisplay.java", "PIXEL_PERFECT", "pixel-perfect"),
            ("WindowBrightness.java", "KEY", "windowBrightness"),
            ("WindowBrightness.java", "FOLLOW", "windowBrightnessFollowSystem"),
        ]
        for filename, name, value in checks:
            with self.subTest(file=filename, name=name):
                assert_literal(self, read(filename), name, value)
        # No renamed or new wallpaper/lockscreen/input-method preference was invented.
        s = read("SettingsActivity.java")
        for forbidden in ("wallpaper", "lock_screen", "lockscreen", "input_method", "gpu_driver_mode"):
            self.assertNotIn(forbidden, s.lower())

    def test_03_shared_preferences_preserved(self):
        s = read("SettingsActivity.java")
        self.assertNotIn(".clear()", s)
        self.assertNotIn(".remove(", s)
        # Only the existing preference files are read or written.
        names = set(re.findall(r'getSharedPreferences\(([^,]+),', s))
        self.assertTrue(names <= {"Ui.PREFS", "PhoneDisplay.PREFS", '"panel"'}, names)
        # Writes are limited to the pre-existing F18 keys/classes.
        writes = re.findall(r"\.edit\(\)\.put(?:Boolean|Int|Float|String)\(([^,]+),", s)
        allowed = {
            "Ui.ANIME_ICON", "Ui.THEME_LIGHT_GREEN", "Ui.SHOW_IOS_FPS",
            "MainActivity.NAV_BAR", "MainActivity.PIP",
            "QuickButton.ENABLED", "CameraLink.ENABLED", "CameraLink.GALLERY_SYNC",
            "PhoneDisplay.WIDTH", "PhoneDisplay.SCALE", "PhoneDisplay.PIXEL_PERFECT",
        }
        self.assertTrue(writes, "expected SettingsActivity writes")
        for w in writes:
            if "?" in w:  # a ternary selecting between two existing PhoneDisplay keys
                for token in ("PhoneDisplay.WIDTH", "PhoneDisplay.SCALE"):
                    self.assertIn(token, w)
                continue
            self.assertIn(w.strip(), allowed, w)
        self.assertFalse(any('"' in w or "'" in w for w in writes), writes)
        # Choosing a mode delegates to the existing saving methods, which keep their keys.
        self.assertIn("modes[which].save(this);", s)
        # Ui only uses the panel preferences file and does not clear anything.
        ui = read("Ui.java")
        self.assertNotIn(".clear()", ui)
        self.assertNotIn(".remove(", ui)

    def test_04_default_values(self):
        ui = read("Ui.java")
        self.assertEqual(ui.count('getBoolean(THEME_LIGHT_GREEN, false)'), 1)
        self.assertEqual(ui.count('getBoolean(ANIME_ICON, true)'), 1)
        self.assertEqual(ui.count('getBoolean(SHOW_IOS_FPS, false)'), 1)
        s = read("SettingsActivity.java")
        self.assertIn("Ui.animeIcon(this)", s)
        self.assertIn("Ui.lightTheme(this)", s)
        self.assertIn("Ui.showIosFps(this)", s)
        self.assertIn("prefs.getInt(PhoneDisplay.WIDTH, Device.displayDefaultPoints(this))", s)
        self.assertIn("prefs.getInt(PhoneDisplay.SCALE, 3)", s)
        self.assertIn("prefs.getBoolean(QuickButton.ENABLED, false)", s)
        self.assertIn("prefs.getBoolean(CameraLink.ENABLED, true)", s)
        self.assertIn("prefs.getBoolean(MainActivity.NAV_BAR, false)", s)
        self.assertIn("prefs.getBoolean(MainActivity.PIP, false)", s)
        self.assertIn("putBoolean(Ui.SHOW_IOS_FPS, checked)", s)
        gpu = read("Gpu.java")
        self.assertIn("getString(PREF, SAFE.name())", gpu)
        self.assertIn("return prefs.getBoolean(LEGACY_CAP_60, false) ? HZ60 : AUTO;", gpu)
        fps = read("FpsOverlay.java")
        self.assertIn('prefs.getFloat(POS_X, 1f), 0f, 1f', fps)
        self.assertIn('prefs.getFloat(POS_Y, 0f), 0f, 1f', fps)
        wb = read("WindowBrightness.java")
        self.assertIn("prefs.getBoolean(FOLLOW, !prefs.contains(KEY))", wb)

    def test_05_dark_light_theme_resources(self):
        colors = {n.get("name"): n.text for n in xml(RES / "values/colors.xml") if n.tag == "color"}
        for name in ("bg", "card", "text_primary", "light_bg", "light_card", "light_text_primary",
                     "dialog_message", "dialog_input_fill", "light_dialog_message", "light_dialog_input_fill",
                     "light_error"):
            self.assertIn(name, colors)
        self.assertNotEqual(colors["bg"], colors["light_bg"])
        styles = {n.get("name"): n for n in xml(RES / "values/styles.xml") if n.tag == "style"}
        for name in ("Idroid.Dialog", "F18.Light.Dialog", "Text.Idroid.DialogMessage",
                     "Text.F18.Light.DialogMessage", "Widget.Idroid.Dialog.Button",
                     "Widget.F18.Light.Dialog.Button"):
            self.assertIn(name, styles)
        for name, bg, msg, btn in [
            ("Idroid.Dialog", "@drawable/dialog_bg", "@style/Text.Idroid.DialogMessage", "@style/Widget.Idroid.Dialog.Button"),
            ("F18.Light.Dialog", "@drawable/dialog_bg_light", "@style/Text.F18.Light.DialogMessage", "@style/Widget.F18.Light.Dialog.Button"),
        ]:
            items = {i.get("name"): i.text for i in styles[name]}
            self.assertEqual(items["android:windowBackground"], bg)
            self.assertEqual(items["android:textAppearanceMedium"], msg)
            self.assertEqual(items["android:buttonBarButtonStyle"], btn)
            self.assertIn("android:backgroundDimAmount", items)
        themes = {n.get("name"): {i.get("name"): i.text for i in n if i.tag == "item"}
                  for n in xml(RES / "values/themes.xml") if n.tag == "style"}
        self.assertEqual(themes["Panel"]["android:alertDialogTheme"], "@style/Idroid.Dialog")
        self.assertEqual(themes["Panel"]["android:dialogTheme"], "@style/Idroid.Dialog")
        self.assertEqual(themes["Theme.F18Light"]["android:alertDialogTheme"], "@style/F18.Light.Dialog")
        v31 = {n.get("name"): {i.get("name"): i.text for i in n if i.tag == "item"}
               for n in xml(RES / "values-v31/themes.xml") if n.tag == "style"}
        self.assertEqual(v31["Panel"]["android:alertDialogTheme"], "@style/Idroid.Dialog")
        self.assertEqual(v31["Panel"]["android:dialogTheme"], "@style/Idroid.Dialog")
        dimens = {n.get("name"): n.text for n in xml(RES / "values/dimens.xml") if n.tag == "dimen"}
        self.assertEqual(dimens["overlay_corner"], "28dp")
        for drawable in ("dialog_bg.xml", "dialog_bg_light.xml"):
            self.assertIn("@dimen/overlay_corner", (RES / "drawable" / drawable).read_text())
        self.assertIn("@color/dialog_input_fill", (RES / "drawable/dialog_input_bg.xml").read_text())
        self.assertIn("@color/light_dialog_input_fill", (RES / "drawable/dialog_input_bg_light.xml").read_text())

    def test_06_chinese_resources_complete(self):
        result = subprocess.run(
            [sys.executable, str(ROOT / "scripts/check-translations.py"),
             "--require-complete", "values-zh", "values-b+zh+Hant"],
            cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        # Every string referenced by the settings, dialogs, UI kit and service manager exists
        # in English, Simplified Chinese and Traditional Chinese.
        keys = set()
        for name in ("SettingsActivity.java", "Ui.java", "Dialogs.java", "ServiceManagerActivity.java"):
            keys.update(re.findall(r"(?<!android\.)R\.string\.([A-Za-z0-9_]+)", read(name)))
        resources = {folder: strings(folder) for folder in ("values", "values-zh", "values-b+zh+Hant")}
        for key in sorted(keys):
            for folder, table in resources.items():
                self.assertIn(key, table, f"{folder} missing {key}")
                self.assertTrue(table[key][1].strip(), f"{folder} has empty {key}")
        # Traditional Chinese is actually Traditional, not a Simplified copy.
        hant = resources["values-b+zh+Hant"]
        self.assertIn("顯示與圖形", hant["settings_cat_display"][1])
        self.assertIn("進階設定", hant["settings_cat_advanced"][1])
        self.assertIn("設定", hant["settings_title"][1])
        # No hard-coded Chinese UI literals remain in the Settings or ServiceManager activities.
        for name in ("SettingsActivity.java", "ServiceManagerActivity.java"):
            source = read(name)
            for literal in re.findall(r'"((?:\\.|[^"\\])*)"', source):
                self.assertIsNone(re.search(r"[\u4e00-\u9fff]", literal), f"{name}: {literal}")
        # New/updated settings strings are not left as English defaults in zh/zh-Hant.
        for key in ("settings_cat_display", "settings_cat_controls", "settings_cat_desktop",
                    "settings_cat_advanced", "settings_device_info", "settings_service_manager",
                    "service_manager_title", "about_feedback"):
            self.assertNotEqual(resources["values"][key][1], resources["values-zh"][key][1])
            self.assertNotEqual(resources["values"][key][1], resources["values-b+zh+Hant"][key][1])
        # Formatting arguments match between all three locales.
        for key, (_, en) in resources["values"].items():
            self.assertEqual(formats(en), formats(resources["values-zh"][key][1]), key)
            self.assertEqual(formats(en), formats(resources["values-b+zh+Hant"][key][1]), key)

    def test_07_dialog_sheet_lifecycle(self):
        # All alert dialogs go through Dialogs.builder (including Panel/Activity dialogs).
        for path in SRC.glob("*.java"):
            source = path.read_text(encoding="utf-8")
            if path.name == "Dialogs.java":
                self.assertIn("new AlertDialog.Builder(context, theme)", source)
            else:
                self.assertNotIn("new AlertDialog.Builder", source, path.name)
                self.assertNotIn("new android.app.AlertDialog.Builder", source, path.name)
        dialogs = read("Dialogs.java")
        self.assertIn("Ui.dialogTheme((Activity) context)", dialogs)
        self.assertIn("R.style.Idroid_Dialog", dialogs)
        self.assertIn("R.color.light_error", dialogs)
        self.assertIn("R.color.error", dialogs)
        self.assertNotRegex(dialogs, r"static\s+.*Activity\s+\w+\s*;")
        s = read("SettingsActivity.java")
        self.assertIn("diagnostics.resume();", s)
        self.assertIn("diagnostics.pause();", s)
        self.assertIn("if (crashes != null) crashes.dismiss();", s)
        self.assertIn("if (isFinishing() || isDestroyed()) return;", s)
        self.assertIn("if (!device.ios() || crashes != null) return;", s)
        self.assertIn("dialog.setOnDismissListener(d -> crashes = null);", s)
        self.assertIn("if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;", s)
        self.assertIn("if (isFinishing() || isDestroyed()) return;", s)
        self.assertIn("if (logsDetail != null)", s)
        # Sheet lifecycles remain intact: install history cancels its timer on dismiss,
        # guest quick actions/ clipboard use the unified dialogs.
        self.assertIn("dialog.setOnDismissListener(d -> timer.shutdownNow());", read("InstallHistory.java"))
        self.assertIn("Dialogs.danger(Dialogs.builder(activity)", read("GuestQuickActions.java"))
        self.assertIn("Dialogs.builder(a).setTitle(R.string.clip_title)", read("GuestClipboard.java"))
        self.assertIn("b.setSingleChoiceItems(labels, checked, (dialog, which) -> {\n            dialog.dismiss();", read("Ui.java"))
        # Destructive actions are tinted with danger().
        self.assertIn("Dialogs.danger(Dialogs.builder(this)", s)
        self.assertIn("Dialogs.danger(Dialogs.builder(this)", read("SetupActivity.java"))
        self.assertIn("Dialogs.danger(shown)", read("Installer.java"))
        self.assertIn("Dialogs.tint(shown, android.content.DialogInterface.BUTTON_NEUTRAL, R.color.error)", read("ExitReport.java"))

    def test_08_back_navigation(self):
        s = read("SettingsActivity.java")
        back = s[s.index("private void goBack()"):s.index("private void go(Page p)")]
        self.assertIn("case MAIN: finish(); return;", back)
        self.assertIn("case TEXT: go(Page.LICENSES); return;", back)
        self.assertIn("case LICENSES: go(Page.ABOUT); return;", back)
        self.assertIn("default: go(Page.MAIN);", back)
        self.assertIn("private void go(Page p) {\n        page = p;\n        hint = null;", s)
        self.assertIn("scroll.scrollTo(0, 0);", s)
        self.assertIn('out.putString("page", page.name());', s)
        self.assertIn('page = Page.valueOf(saved.getString("page", Page.MAIN.name()));', s)
        self.assertIn("catch (IllegalArgumentException e)", s)
        self.assertIn("registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack)", s)
        self.assertIn("public void onBackPressed()", s)
        # Opening licenses from About and backing out returns to About, then main.
        about = s[s.index("private void about()"):s.index("private void licenses()")]
        self.assertIn("go(Page.LICENSES)", about)

    def test_09_legacy_setting_migration(self):
        gpu = read("Gpu.java")
        refresh = gpu[gpu.index("enum RefreshMode"):gpu.index("static int limitedRate")]
        self.assertIn('PREF = "refresh_mode"', refresh)
        self.assertIn('LEGACY_CAP_60 = "cap-60hz"', refresh)
        self.assertIn('String saved = prefs.getString(PREF, null);', refresh)
        self.assertIn('if (saved == null) return prefs.getBoolean(LEGACY_CAP_60, false) ? HZ60 : AUTO;', refresh)
        self.assertIn('catch (IllegalArgumentException e) { return AUTO; }', refresh)
        self.assertIn("void save(Context c) {\n            c.getSharedPreferences(\"panel\", Context.MODE_PRIVATE).edit().putString(PREF, name()).apply();", refresh)
        turnip = gpu[gpu.index("enum TurnipMode"):gpu.index("static boolean carriesTurnip")]
        self.assertIn('PREF = "turnip_mode"', turnip)
        self.assertIn('String saved = c.getSharedPreferences("panel", Context.MODE_PRIVATE).getString(PREF, SAFE.name());', turnip)
        self.assertIn("catch (IllegalArgumentException e) { return SAFE; }", turnip)
        s = read("SettingsActivity.java")
        self.assertIn("prefs.getInt(PhoneDisplay.WIDTH, Device.displayDefaultPoints(this))", s)
        self.assertIn("prefs.getInt(PhoneDisplay.SCALE, 3)", s)
        self.assertNotIn(".edit().clear()", s)
        self.assertNotIn(".remove(", s)
        # Existing setup / crash preferences are untouched.
        for filename, key in [("SetupActivity.java", "setup"), ("ExitReport.java", "guest-exit")]:
            self.assertIn(key, read(filename))

    def test_10_fps_overlay_compatibility(self):
        for name in ("FpsOverlay.java",):
            digest = hashlib.sha256((SRC / name).read_bytes()).hexdigest()
            self.assertEqual(digest, FROZEN_HASHES[name], name)
        self.assertEqual(read("Ui.java").count('getBoolean(SHOW_IOS_FPS, false)'), 1)
        s = read("SettingsActivity.java")
        self.assertIn("Ui.showIosFps(this)", s)
        self.assertIn(".putBoolean(Ui.SHOW_IOS_FPS, checked).apply()", s)
        self.assertIn("settings_ios_fps_drag_hint", s)
        self.assertIn('POS_X = "ios_fps_x"', read("FpsOverlay.java"))
        self.assertIn('POS_Y = "ios_fps_y"', read("FpsOverlay.java"))
        self.assertIn("prefs.edit().putFloat(POS_X, fracX).putFloat(POS_Y, fracY).apply();", read("FpsOverlay.java"))
        main = read("MainActivity.java")
        self.assertIn("Ui.showIosFps(this)", main)
        self.assertIn("new FpsOverlay(this, panel)", main)

    def test_11_gpu_driver_options_compatibility(self):
        # GPU configuration/compatibility sources stay byte-identical to the 1197 baseline.
        for name in ("Gpu.java", "GpuInitPolicy.java", "PanelOutbox.java"):
            digest = hashlib.sha256((SRC / name).read_bytes()).hexdigest()
            self.assertEqual(digest, FROZEN_HASHES[name], name)
        # F3 is explicitly authorized to modify PanelLink.java for connectionGeneration.
        # Accept only the frozen baseline or the exact F3-authorized revision; reject anything else.
        panel_link_digest = hashlib.sha256((SRC / "PanelLink.java").read_bytes()).hexdigest()
        self.assertIn(
            panel_link_digest,
            (FROZEN_HASHES["PanelLink.java"], F3_AUTHORIZED_PANEL_LINK_SHA256),
            "PanelLink.java must remain frozen or match the exact F3-authorized revision",
        )
        # b8a1ffe8 is authorized to add the opt-in IDROID_PRIVACY_BUILD remap to gpu/env.sh.
        # Only the frozen 1197 or exact b8a1ffe8 revision is accepted.
        gpu_env_digest = hashlib.sha256((ROOT / "gpu/env.sh").read_bytes()).hexdigest()
        self.assertIn(
            gpu_env_digest,
            (FROZEN_GPU_ENV_SHA256, PRIVACY_BUILD_GPU_ENV_SHA256),
            "gpu/env.sh must remain frozen or match the exact privacy-build revision",
        )
        gpu = read("Gpu.java")
        # R118.2: GPU driver preference is device-vendor aware and shown in Settings.
        self.assertIn("GpuInitPolicy.availableDrivers(", gpu)
        self.assertIn("GpuInitPolicy.effectiveDriverMode(", gpu)
        self.assertIn("GpuInitPolicy.orderDrivers(available, mode,", gpu)
        s = read("SettingsActivity.java")
        self.assertIn("R.string.settings_gpu_driver_auto", s)
        self.assertIn("R.string.settings_turnip_mode", s)
        self.assertIn("chooseTurnipMode(mode)", s)
        self.assertIn("chooseGpuDriver(selectedDriver)", s)
        self.assertIn("Gpu.lastLoaded(this)", s)
        self.assertIn("gpu_driver_mode", read("Gpu.java"))
        # Protected GPU/kernel sources are untouched relative to the frozen 1197 baseline,
        # except the exact revisions pinned above: F3-authorized PanelLink.java and the
        # b8a1ffe8 opt-in privacy mapping in gpu/env.sh. No other GPU-tree file may change.
        if (ROOT / ".git").exists():
            # The protected-path diff is defined against the private 1197 baseline;
            # on a standalone public import that commit is not an ancestor, so the
            # source-hash checks above remain authoritative.
            frozen_is_ancestor = subprocess.run(
                ["git", "-C", str(ROOT), "merge-base", "--is-ancestor", FROZEN, "HEAD"],
                capture_output=True,
            ).returncode == 0
            if frozen_is_ancestor:
                diff = subprocess.run(
                    ["git", "-C", str(ROOT), "diff", "--name-only", FROZEN, "--",
                     "gpu", "kernel", "app/jni", "app/src/dev/idroid/panel/PanelOutbox.java",
                     "app/src/dev/idroid/panel/Sensor"],
                    capture_output=True, text=True)
                self.assertEqual(diff.returncode, 0, diff.stderr)
                expected_paths = set()
                if gpu_env_digest != FROZEN_GPU_ENV_SHA256:
                    expected_paths.add("gpu/env.sh")
                # R116.10.2 explicitly authorizes the upstream #1860/#1896 phone-display parser
                # in kernel/identity.cpp. Every other protected kernel path stays frozen.
                identity_diff = subprocess.run(
                    ["git", "-C", str(ROOT), "diff", "--name-only", FROZEN, "--", "kernel/identity.cpp"],
                    capture_output=True, text=True)
                self.assertEqual(identity_diff.returncode, 0, identity_diff.stderr)
                if identity_diff.stdout.strip():
                    expected_paths.add("kernel/identity.cpp")
                self.assertEqual(set(filter(None, diff.stdout.splitlines())), expected_paths,
                                 "only the pinned authorizations may touch protected GPU/kernel paths")
                panel_link_diff = subprocess.run(
                    ["git", "-C", str(ROOT), "diff", "--name-only", FROZEN, "--",
                     "app/src/dev/idroid/panel/PanelLink.java"],
                    capture_output=True, text=True)
                self.assertEqual(panel_link_diff.returncode, 0, panel_link_diff.stderr)
                if panel_link_digest == FROZEN_HASHES["PanelLink.java"]:
                    self.assertEqual(panel_link_diff.stdout.strip(), "")
                else:
                    self.assertEqual(
                        panel_link_diff.stdout.strip(),
                        "app/src/dev/idroid/panel/PanelLink.java",
                        "only the F3-authorized PanelLink.java change is allowed",
                    )

    def test_12_wallpaper_settings_compatibility(self):
        ui = read("Ui.java")
        self.assertIn('THEME_LIGHT_GREEN = "theme_light_green"', ui)
        self.assertIn('ANIME_ICON = "anime_icon"', ui)
        self.assertIn("getBoolean(THEME_LIGHT_GREEN, false)", ui)
        self.assertIn("getBoolean(ANIME_ICON, true)", ui)
        self.assertIn("static void applyIcon(Activity a)", ui)
        self.assertIn("static void applyTheme(Activity a)", ui)
        self.assertIn("R.style.Theme_F18Light", ui)
        s = read("SettingsActivity.java")
        desktop = s[s.index("private void desktopPage()"):s.index("private void advancedPage()")]
        self.assertIn("Ui.animeIcon(this)", desktop)
        self.assertIn("Ui.lightTheme(this)", desktop)
        self.assertIn(".putBoolean(Ui.ANIME_ICON, checked).apply();", desktop)
        self.assertIn(".putBoolean(Ui.THEME_LIGHT_GREEN, checked).apply();", desktop)
        self.assertIn("Ui.applyIcon(this);", desktop)
        self.assertIn("button.post(this::recreate);", desktop)
        self.assertIn("settings_desktop_note", desktop)
        # No invented dynamic-wallpaper/lockscreen preference keys.
        self.assertNotIn("dynamic_wallpaper", s.lower())
        self.assertNotIn("lockscreen", s.lower())

    def test_13_f3_input_bridge_check(self):
        """Independent F3 input bridge check, separate from the GPU compatibility scope."""
        panel_link = read("PanelLink.java")
        self.assertEqual(
            hashlib.sha256((SRC / "PanelLink.java").read_bytes()).hexdigest(),
            F3_AUTHORIZED_PANEL_LINK_SHA256,
            "PanelLink.java must be the exact F3-authorized revision",
        )
        self.assertIn("private volatile int connectionGeneration;", panel_link)
        self.assertIn("int generation() {\n        return connectionGeneration;\n    }", panel_link)
        self.assertIn("++connectionGeneration;", panel_link)
        self.assertIn("if (notified) ++connectionGeneration;", panel_link)

        panel_view = read("PanelView.java")
        self.assertIn("private int linkGeneration;", panel_view)
        self.assertIn("this.linkGeneration = link == null ? 0 : link.generation();", panel_view)
        self.assertIn("if (gen < linkGeneration) return;", panel_view)
        self.assertIn("boolean newGeneration = gen != linkGeneration;", panel_view)
        self.assertIn("linkGeneration = gen;", panel_view)
        # F1/F2/F3 input bridge safety paths remain present in PanelView.
        self.assertIn("private void cancelRemainingContacts(long now) {", panel_view)
        self.assertIn("void cancelTouches() {", panel_view)
        self.assertIn("cancelRemainingContacts(timeOf(e));", panel_view)
        self.assertIn("if (action == MotionEvent.ACTION_UP) cancelRemainingContacts(timeOf(e));", panel_view)
        self.assertIn("++unmatchedPointerEvents;", panel_view)
        self.assertIn("protected void onDetachedFromWindow() {\n        cancelTouches();", panel_view)
        self.assertIn("if (!hasFocus) cancelTouches();", panel_view)
        self.assertIn("public void surfaceDestroyed(SurfaceHolder holder) {\n        cancelTouches();", panel_view)
        # F2 lifecycle cancellation in MainActivity.
        main = read("MainActivity.java")
        self.assertGreaterEqual(main.count("panel.cancelTouches();"), 1)

        # Independent F3 input host tests from the merged commit line must be present.
        for name in ("PanelOutboxStressTest.java", "inputlifetest.cpp"):
            self.assertTrue((ROOT / "tests/host" / name).is_file(), f"missing F3 host test {name}")

    def test_14_display_mode_ui_and_persistence(self):
        """R116.10.1 Display -> Auto/Fit/Fill/Native entry, saved and restored."""
        s = read("SettingsActivity.java")
        self.assertIn("DisplaySetting.load(this)", s)
        self.assertIn("DisplaySetting.save(this, modes[which]);", s)
        self.assertIn("R.string.settings_display_mode", s)
        self.assertIn("R.string.display_mode_auto", s)
        self.assertIn("R.string.display_mode_fit", s)
        self.assertIn("R.string.display_mode_fill", s)
        self.assertIn("R.string.display_mode_native", s)
        ds = read("DisplaySetting.java")
        self.assertIn('KEY = "display_mode"', ds)
        self.assertIn("PhoneDisplay.PREFS", ds)
        self.assertIn("DisplayMode.Mode.AUTO", ds)
        dm = read("DisplayMode.java")
        for token in ("AUTO", "FIT", "FILL", "NATIVE"):
            self.assertIn(token, dm)
        pv = read("PanelView.java")
        self.assertIn("DisplayMode.layout(displayMode", pv)
        self.assertIn("DisplaySetting.load(context)", pv)
        self.assertIn("void setDisplayMode(DisplayMode.Mode mode)", pv)
        main = read("MainActivity.java")
        self.assertIn("panel.setDisplayMode(DisplaySetting.load(this))", main)
        self.assertIn("panel.refreshLayout()", main)
        self.assertIn("Device.rememberNavigationInsets", main)
        for folder in ("values", "values-zh", "values-b+zh+Hant"):
            res = strings(folder)
            for key in ("settings_display_mode", "display_mode_auto", "display_mode_fit",
                        "display_mode_fill", "display_mode_native", "display_mode_hint"):
                self.assertIn(key, res, f"{folder} missing {key}")
                self.assertTrue(res[key][1].strip(), f"{folder} empty {key}")

    def test_15_upstream_display_integration(self):
        """R116.10.2: upstream #1860/#1896 geometry, pixel-perfect and nav/panel follow-ups."""
        pd = read("PhoneDisplay.java")
        for token in ("PIXEL_PERFECT", "usablePanel", "snapToHostRim", "overrides(",
                      "shortSide", "longSide", "406", "BootStats.optionWidth"):
            self.assertIn(token, pd, token)
        self.assertRegex(pd, r"WIDTHS\s*=\s*\{[^}]*406[^}]*\}")
        dev = read("Device.java")
        self.assertIn("static PhoneDisplay phoneDisplay(Context c, int points, int quality)", dev)
        self.assertIn("PhoneDisplay.usablePanel", dev)
        self.assertIn("WindowInsets.Type.navigationBars()", dev)
        self.assertIn("rememberNavigationInsets", dev)
        ker = read("Kernel.java")
        self.assertIn("Device.phoneDisplay(c,", ker)
        self.assertIn("PhoneDisplay.overrides(extra)", ker)
        # Gpu.java remains frozen: geometry consistency is achieved without touching it.
        self.assertEqual(hashlib.sha256((SRC / "Gpu.java").read_bytes()).hexdigest(),
                         FROZEN_HASHES["Gpu.java"])
        pv = read("PanelView.java")
        for token in ("phoneDisplayPrefs", "pixelPerfect", "nativeSizeLayout",
                      "refreshPixelPerfect", "PhoneDisplay.snapToHostRim",
                      "DisplayMode.hairlineSnap", "nativeSize"):
            self.assertIn(token, pv, token)
        self.assertIn("registerOnSharedPreferenceChangeListener(phoneDisplayChanged)", pv)
        self.assertIn("unregisterOnSharedPreferenceChangeListener(phoneDisplayChanged)", pv)
        dm = read("DisplayMode.java")
        self.assertIn("static boolean hairlineSnap(", dm)
        sa = read("SettingsActivity.java")
        self.assertIn("Device.phoneDisplay(this,", sa)
        self.assertIn("R.string.phone_pixel_perfect", sa)
        self.assertIn("PhoneDisplay.PIXEL_PERFECT", sa)
        ident = (ROOT / "kernel/identity.cpp").read_text(encoding="utf-8")
        self.assertIn("sscanf(spec, \"%4ux%4u@%1u\"", ident)
        # R118-D: display limits are profile-driven (D27 upstream / D93 402pt), not a
        # hard-coded list in identity.cpp. The profiles live in kernel/device_profile.cpp.
        self.assertIn("display_profile_for_model", ident)
        self.assertIn("dp->allowed_points[i]", ident)
        prof = (ROOT / "kernel/device_profile.cpp").read_text(encoding="utf-8")
        self.assertRegex(prof, r"kD27Display = \{[^}]*320, 346, 360, 390, 406, 460, 520")
        self.assertRegex(prof, r"kD93Display = \{[^}]*402,[^}]*1206,[^}]*2622")
        self.assertIn("default_points=*/402", prof)
        for folder in ("values", "values-zh", "values-b+zh+Hant"):
            res = strings(folder)
            for key in ("phone_pixel_perfect", "phone_pixel_perfect_detail"):
                self.assertIn(key, res, f"{folder} missing {key}")
                self.assertTrue(res[key][1].strip(), f"{folder} empty {key}")
        self.assertNotEqual(strings("values-zh")["phone_pixel_perfect"][1],
                            strings("values-b+zh+Hant")["phone_pixel_perfect"][1])


    def test_16_display_defaults_restore(self):
        """R116.10.6: Settings -> Display restore-defaults entry, dialog and atomic scope."""
        sa = read("SettingsActivity.java")
        self.assertIn("R.string.settings_restore_display_defaults", sa)
        self.assertIn("R.string.settings_restore_display_title", sa)
        self.assertIn("R.string.settings_restore_display_message", sa)
        self.assertIn("R.string.settings_restore_display_cancel", sa)
        self.assertIn("R.string.settings_restore_display_restore", sa)
        self.assertIn("Dialogs.builder(this)", sa)
        self.assertIn("DisplayDefaults.restore(this)", sa)
        self.assertIn("render();  // show the restored", sa)
        dd = read("DisplayDefaults.java")
        self.assertIn("putString(DisplaySetting.KEY, DisplayMode.Mode.AUTO.key())", dd)
        self.assertIn("Device.displayDefaultPoints(c)", dd)
        self.assertIn("putInt(PhoneDisplay.WIDTH, defaultPoints)", dd)
        self.assertIn("putInt(PhoneDisplay.SCALE, PhoneDisplay.AUTO)", dd)
        self.assertIn("putBoolean(PhoneDisplay.PIXEL_PERFECT, false)", dd)
        self.assertIn(".commit();", dd)
        self.assertEqual(dd.count(".edit()"), 1, "restore must be one atomic Editor transaction")
        self.assertNotIn(".clear()", dd)
        self.assertNotIn(".remove(", dd)
        pd = read("PhoneDisplay.java")
        self.assertIn("static final int DEFAULT_WIDTH = 390;", pd)
        for folder in ("values", "values-zh", "values-b+zh+Hant"):
            res = strings(folder)
            for key in ("settings_restore_display_defaults", "settings_restore_display_defaults_detail",
                        "settings_restore_display_title", "settings_restore_display_message",
                        "settings_restore_display_cancel", "settings_restore_display_restore",
                        "settings_restore_display_done"):
                self.assertIn(key, res, f"{folder} missing {key}")
                self.assertTrue(res[key][1].strip(), f"{folder} empty {key}")
        self.assertNotEqual(strings("values-zh")["settings_restore_display_defaults"][1],
                            strings("values-b+zh+Hant")["settings_restore_display_defaults"][1])


    def test_17_feedback_repository_url(self):
        """R116.10.6 feedback: button opens FollowVocal/F18droid/issues, not upstream tiann/iDroid."""
        appinfo = read("AppInfo.java")
        # Upstream attribution/source link stays intact; feedback gets its own official URL.
        self.assertIn('static final String UPSTREAM_REPO = "tiann/iDroid";', appinfo)
        self.assertIn('static final String SOURCE = "https://github.com/" + UPSTREAM_REPO;', appinfo)
        self.assertIn('static final String OFFICIAL_REPO = "FollowVocal/F18droid";', appinfo)
        self.assertIn('static final String FEEDBACK_URL = "https://github.com/FollowVocal/F18droid/issues";', appinfo)
        sa = read("SettingsActivity.java")
        self.assertIn("AppInfo.open(this, AppInfo.FEEDBACK_URL)", sa)
        self.assertIn('"github.com/" + AppInfo.UPSTREAM_REPO, v -> AppInfo.open(this, AppInfo.SOURCE)', sa)
        # No feedback path may still construct the upstream issue URL.
        self.assertNotIn('AppInfo.SOURCE + "/issues"', sa)
        for path in SRC.glob("*.java"):
            source = path.read_text(encoding="utf-8")
            self.assertNotIn("tiann/iDroid/issues", source, path.name)
            self.assertNotRegex(source, r'SOURCE\s*\+\s*"/issues"', path.name)
        # Other GitHub links are unchanged.
        for url in (
            "https://github.com/steelbrain/reims-vgpu",
            "https://github.com/steelbrain/metal2vulkan",
            "https://github.com/blacktop/go-apfs",
            "https://github.com/blacktop/lzfse-cgo",
            "https://github.com/blacktop/go-plist",
            "https://github.com/hashicorp/golang-lru",
        ):
            self.assertIn(url, sa)
        # Feedback label and detail exist in all four locales and name F18droid, not upstream.
        expected_labels = {
            "values": "Feedback",
            "values-zh": "问题反馈",
            "values-b+zh+Hant": "問題回饋",
            "values-ja": "フィードバック",
        }
        for folder, label in expected_labels.items():
            res = strings(folder)
            for key in ("about_feedback", "about_feedback_detail"):
                self.assertIn(key, res, f"{folder} missing {key}")
                self.assertTrue(res[key][1].strip(), f"{folder} empty {key}")
            self.assertEqual(res["about_feedback"][1], label, folder)
            detail = res["about_feedback_detail"][1]
            self.assertIn("F18droid", detail, folder)
            self.assertNotIn("upstream", detail.lower(), folder)
            self.assertNotIn("上游", detail, folder)
            self.assertNotIn("上流", detail, folder)
        self.assertNotEqual(strings("values-zh")["about_feedback_detail"][1],
                            strings("values-b+zh+Hant")["about_feedback_detail"][1])


if __name__ == "__main__":
    unittest.main(verbosity=2)
