# SPDX-License-Identifier: GPL-3.0-or-later
"""Host-only tests for scripts/device.sh's app-target firmware-home selection (R42).

A stub `adb` plays the Android side inside a fake app-data directory. Sourcing
scripts/device.sh with IDROID_TARGET=app must resolve D to the firmware home named by
files/device (files/, files/ios18/, files/pad/) with the same strict profile rules as
scripts/install-ipa.sh, and must reject unreadable/empty/unknown/non-regular profiles
instead of picking a directory that happens to exist. run.sh, boot.sh and test-guest.sh
all source device.sh and use $D; boot.sh keeps the shell target (/data/local/tmp/idroid).

No device, network or real firmware is used. Run: python3 tests/host/test_device_profile.py
"""
import os
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
DEVICE_SH = REPO / "scripts" / "device.sh"
def _conf(key):
    for line in (REPO / "app/standalone.properties").read_text().splitlines():
        if line.startswith(key + "="):
            return line.split("=", 1)[1].strip()
    raise KeyError(key)
APP_ID = os.environ.get("IDROID_PKG", _conf("APPLICATION_ID"))

STUB_ADB = r'''#!/usr/bin/env python3
import os, subprocess, sys
PKG = os.environ.get("STUB_PKG", "org.f18droid.panel")
args = sys.argv[1:]
app = os.environ["STUB_APP"]
if args[:2] == ["shell", "pm"]:
    print("package:/data/app/" + PKG + "/base.apk")
    sys.exit(0)
if args and args[0] == "shell":
    rest = args[1:]
    # source-time calls from device.sh app branch: run-as ... sh -c '<script>'
    joined = " ".join(rest)
    if joined.startswith("run-as " + PKG + " sh -c "):
        script = rest[rest.index("-c") + 1]
        script = script.replace("/data/user/0/" + PKG + "/files", os.path.join(app, "files"))
        p = subprocess.run(["/bin/sh", "-c", script], cwd=app, capture_output=True, text=True)
        sys.stdout.write(p.stdout)
        sys.stderr.write(p.stderr)
        sys.exit(p.returncode)
sys.stderr.write("STUB-ADB-UNHANDLED: " + " ".join(args) + "\n")
sys.exit(93)
'''


class DeviceProfile(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="idroid-device-prof-")
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.stub = os.path.join(self.tmp, "adb")
        Path(self.stub).write_text(STUB_ADB)
        Path(self.stub).chmod(0o755)

    def layout(self, name, device, roots):
        app = os.path.join(self.tmp, name)
        files = os.path.join(app, "files")
        os.makedirs(files)
        dev = os.path.join(files, "device")
        if device == "ABSENT":
            pass
        elif device == "EMPTY":
            Path(dev).write_bytes(b"")
        elif device == "UNREADABLE":
            Path(dev).write_bytes(b"x")
            os.chmod(dev, 0)
        elif device == "BROKEN_LINK":
            os.symlink("/nonexistent-target", dev)
        elif device == "FIFO":
            os.mkfifo(dev)
        elif device == "DIR":
            os.mkdir(dev)
        else:
            Path(dev).write_bytes(device if isinstance(device, bytes) else device.encode())
        for r in roots:
            sub = "" if r == "root" else r + "/"
            os.makedirs(os.path.join(files, sub, "root/sbin"))
            Path(os.path.join(files, sub, "root/sbin/launchd")).write_text("stub")
        return app, files

    def resolve(self, app, timeout=15):
        env = dict(os.environ, IDROID_TARGET="app", ANDROID_SERIAL="STUB", STUB_PKG=APP_ID,
                   STUB_APP=app, PATH=os.path.dirname(self.stub) + os.pathsep + os.environ["PATH"])
        script = ('. "$1" || exit $?; printf "D=%s\\nDEV=%s\\nIK=%s\\n" "$D" "$DEV" "$IK"')
        t0 = time.time()
        p = subprocess.run(["/bin/sh", "-c", script, "sh", str(DEVICE_SH)], env=env,
                           capture_output=True, text=True, timeout=timeout)
        return p, time.time() - t0

    def test_profiles(self):
        cases = [
            ("ios18", "iPhone14,7-ios18", ["ios18"], "ios18"),
            ("ios18-absent-default", "ABSENT", ["ios18"], "ios18"),
            ("ios18-crlf", b"iPhone14,7-ios18\r\n", ["ios18"], "ios18"),
            ("ios18-surrounded", b"  \tiPhone14,7-ios18  \r\n", ["ios18"], "ios18"),
            ("multi-ios18", "iPhone14,7-ios18", ["root", "ios18", "pad"], "ios18"),
        ]
        for name, dev, roots, prof in cases:
            with self.subTest(name):
                app, files = self.layout(name, dev, roots)
                p, _ = self.resolve(app)
                self.assertEqual(p.returncode, 0, p.stderr)
                home = os.path.join(files, prof)
                self.assertIn("D=" + home + "\n", p.stdout, p.stdout + p.stderr)
                self.assertIn("DEV=" + home + "/dev\n", p.stdout)
                self.assertIn("IK=/data/app/" + APP_ID + "/lib/arm64/libikernel.so", p.stdout)

    def test_rejections(self):
        cases = [
            ("legacy-iphone", "iPhone14,7", ["root"], "unsupported iDroid device profile"),
            ("legacy-ipad", "iPad14,1", ["pad"], "unsupported iDroid device profile"),
            ("internal-space", "iPhone 14,7", ["root", "ios18"], "unsupported iDroid device profile"),
            ("internal-newline", b"iPhone14,7\nios18", ["root", "ios18"], "unsupported iDroid device profile"),
            ("unknown", "iPhone99,9", ["root", "ios18", "pad"], "unsupported iDroid device profile"),
            ("empty", "EMPTY", ["root", "ios18"], "empty iDroid device profile"),
            ("whitespace-only", b"   \r\n\t ", ["root", "ios18"], "empty iDroid device profile"),
            ("unreadable", "UNREADABLE", ["root", "ios18"], "cannot read iDroid device profile"),
            ("broken-symlink", "BROKEN_LINK", ["root", "ios18"], "cannot read iDroid device profile"),
            ("dir", "DIR", ["root", "ios18"], "cannot read iDroid device profile"),
            ("missing-root", "iPhone14,7-ios18", ["root"], "not initialized for profile"),
        ]
        for name, dev, roots, needle in cases:
            with self.subTest(name):
                app, _ = self.layout(name, dev, roots)
                p, _ = self.resolve(app)
                self.assertNotEqual(p.returncode, 0, p.stdout + p.stderr)
                self.assertIn(needle, p.stderr, p.stderr)
                self.assertNotIn("D=", p.stdout)

    def test_fifo_does_not_block(self):
        app, _ = self.layout("fifo", "FIFO", ["root", "ios18"])
        p, elapsed = self.resolve(app, timeout=10)
        self.assertNotEqual(p.returncode, 0)
        self.assertLess(elapsed, 5, "FIFO device file must be refused before reading")
        self.assertIn("cannot read iDroid device profile", p.stderr)

    def test_consumers_use_device_sh_and_D(self):
        # run.sh (used by test-guest.sh for every test) and boot.sh take the app target's
        # firmware home from device.sh; test-guest.sh runs tests through scripts/run.sh.
        for name in ("run.sh", "boot.sh"):
            text = (REPO / "scripts" / name).read_text()
            self.assertIn(". scripts/device.sh", text, name)
            self.assertIn("$D", text, name)
        guest = (REPO / "scripts" / "test-guest.sh").read_text()
        self.assertIn("scripts/run.sh", guest)
        self.assertIn("files/ios18", DEVICE_SH.read_text())


if __name__ == "__main__":
    unittest.main(verbosity=2)
