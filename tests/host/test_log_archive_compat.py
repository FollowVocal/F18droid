# SPDX-License-Identifier: GPL-3.0-or-later
"""R116.10: new F18droid-logs archive naming plus legacy idroid-logs compatibility."""

import importlib.util
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/dev/idroid/panel"
SCRIPT = ROOT / "scripts/f18droid-logs.py"

spec = importlib.util.spec_from_file_location("f18droid_logs", SCRIPT)
f18droid_logs = importlib.util.module_from_spec(spec)
spec.loader.exec_module(f18droid_logs)

FILES = {
    "device.txt": b"device\n",
    "logcat.txt": b"logcat\n",
    "ikernel.log": b"kernel\n",
    "crash/mobile/old.ips": b"crash\n",
}


def make_zip(path, prefix=""):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in FILES.items():
            z.writestr(prefix + name, data)


class LogArchiveCompatTest(unittest.TestCase):
    def test_01_real_logshare_source_uses_new_name_and_root_only(self):
        source = (SRC / "LogShare.java").read_text(encoding="utf-8")
        self.assertIn('ARCHIVE_PREFIX = "F18droid-logs-"', source)
        self.assertIn('ROOT = "F18droid-logs/"', source)
        self.assertNotIn('"idroid-logs-', source)
        self.assertEqual(source.count("new ZipEntry("), 3)
        self.assertEqual(source.count("new ZipEntry(ROOT +"), 3)
        # Only the archive name and entry root changed; format/tail/compression/share stay.
        for needle in ("LOG_TAIL = 16L << 20", "new ZipOutputStream(new FileOutputStream(zip))",
                       "SimpleDateFormat(\"yyyyMMdd-HHmmss\", Locale.ROOT)",
                       "new Intent(Intent.ACTION_SEND)", "setType(\"application/zip\")",
                       "LogProvider.uri(a, zip)", "new SimpleDateFormat(\"yyyy-MM-dd HH:mm:ss\""):
            self.assertIn(needle, source, needle)

    def test_02_new_archive_name_and_root_layout(self):
        self.assertEqual(f18droid_logs.archive_kind("F18droid-logs-20261221-203000.zip"),
                         f18droid_logs.ROOTED_KIND)
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "F18droid-logs-20261221-203000.zip"
            make_zip(path, "F18droid-logs/")
            archive = f18droid_logs.open_logs(path)
            self.assertEqual(archive.kind, f18droid_logs.ROOTED_KIND)
            self.assertEqual(archive.names, sorted(FILES))
            for name, data in FILES.items():
                self.assertEqual(archive.read(name), data)

    def test_03_legacy_idroid_archive_remains_readable(self):
        self.assertEqual(f18droid_logs.archive_kind("idroid-logs-20261221-182310.zip"),
                         f18droid_logs.LEGACY_KIND)
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "idroid-logs-20261221-182310.zip"
            make_zip(path)
            archive = f18droid_logs.open_logs(path)
            self.assertEqual(archive.kind, f18droid_logs.LEGACY_KIND)
            self.assertEqual(archive.names, sorted(FILES))
            for name, data in FILES.items():
                self.assertEqual(archive.read(name), data)

    def test_04_same_normalized_view_for_old_and_new(self):
        with tempfile.TemporaryDirectory() as d:
            old = Path(d) / "idroid-logs-20261221-182310.zip"
            new = Path(d) / "F18droid-logs-20261221-203000.zip"
            make_zip(old)
            make_zip(new, "F18droid-logs/")
            a, b = f18droid_logs.open_logs(old), f18droid_logs.open_logs(new)
            self.assertEqual(a.names, b.names)
            for name in a.names:
                self.assertEqual(a.read(name), b.read(name), name)

    def test_05_mixed_or_traversal_archives_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            mixed = Path(d) / "F18droid-logs-20261221-203000.zip"
            with zipfile.ZipFile(mixed, "w") as z:
                z.writestr("F18droid-logs/device.txt", "x")
                z.writestr("ikernel.log", "y")
            with self.assertRaises(f18droid_logs.LogArchiveError):
                f18droid_logs.open_logs(mixed)
            bad = Path(d) / "idroid-logs-20261221-182310.zip"
            with zipfile.ZipFile(bad, "w") as z:
                z.writestr("../escape.txt", "x")
            with self.assertRaises(f18droid_logs.LogArchiveError):
                f18droid_logs.open_logs(bad)

    def test_06_cli_lists_both_layouts(self):
        with tempfile.TemporaryDirectory() as d:
            old = Path(d) / "idroid-logs-20261221-182310.zip"
            new = Path(d) / "F18droid-logs-20261221-203000.zip"
            make_zip(old)
            make_zip(new, "F18droid-logs/")
            for path in (old, new):
                out = subprocess.run([sys.executable, str(SCRIPT), "list", str(path)],
                                     check=True, capture_output=True, text=True).stdout.splitlines()
                self.assertEqual(out, sorted(FILES))

    def test_07_issue_template_uses_new_name(self):
        form = (ROOT / ".github/ISSUE_TEMPLATE/bug.yml").read_text(encoding="utf-8")
        self.assertIn("F18droid-logs-*.zip", form)
        self.assertIn("older idroid-logs-*.zip files are still accepted", form)


if __name__ == "__main__":
    unittest.main(verbosity=2)