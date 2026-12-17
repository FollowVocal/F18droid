# SPDX-License-Identifier: GPL-3.0-or-later
"""Host-only tests for scripts/install-ipa.sh's device-profile handling (no device, no network).

A stub `adb` emulates the Android side inside a fake app-data directory; the test fixture IPA
contains a minimal arm64 Mach-O so ipa-preflight.py accepts it. Covers the R40/R41 strict
device-file rules (absent vs unreadable vs empty vs non-regular vs broken symlink vs unknown,
Device.java-like trim keeping internal spaces, CRLF), multi-firmware selection, su-branch
HOME_DIR owner handling, no-write assertions on every failure, and preflight-before-adb.

Run: python3 tests/host/test_install_ipa_profiles.py
"""
import os
import plistlib
import shutil
import stat
import struct
import subprocess
import tempfile
import time
import unittest
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
INSTALL = REPO / "scripts" / "install-ipa.sh"
def _conf(key):
    for line in (REPO / "app/standalone.properties").read_text().splitlines():
        if line.startswith(key + "="):
            return line.split("=", 1)[1].strip()
    raise KeyError(key)
APP_ID = os.environ.get("IDROID_PKG", _conf("APPLICATION_ID"))

ARM64 = 0x0100000C


def thin_arm64():
    # Minimal thin arm64 MH_EXECUTE (no encryption): enough for ipa-preflight.py and the
    # bundle checks; the installer side is not reached because adb is a stub.
    command = struct.pack("<6I", 0x2C, 24, 0, 0, 0, 0)
    return struct.pack("<8I", 0xFEEDFACF, ARM64, 0, 2, 1, len(command), 0, 0) + command


STUB_ADB = r'''#!/usr/bin/env python3
import base64, os, re, sys
LOG = os.environ.get("STUB_LOG", "/tmp/stub-adb.log")
APP = os.environ["STUB_APP_DATA"]
PKG = os.environ.get("STUB_PKG", "org.f18droid.panel")
SU = os.environ.get("STUB_SU", "0") == "1"
RUNAS = os.environ.get("STUB_RUN_AS", "1") == "1"
BIN = os.environ.setdefault("STUB_BIN", os.path.join(APP, ".stubbin"))
os.makedirs(BIN, exist_ok=True)
open(LOG, "a").write(" ".join(sys.argv[1:]) + "\n")
def shim(name, body):
    p = os.path.join(BIN, name)
    open(p, "w").write("#!/bin/sh\n" + body)
    os.chmod(p, 0o755)
shim("stat", 'printf "stat %s\\n" "$*" >> "${STUB_LOG}.stat"\ncase "$*" in *"-c %u:%g"*) echo 501:501;; *) echo "501 501";; esac\nexit 0\n')
shim("chown", 'printf "chown %s\\n" "$*" >> "${STUB_LOG}.chown"\nexit 0\n')
args = sys.argv[1:]
if args and args[0] == "devices":
    print("List of devices attached")
    print("STUBDEVICE              device usb:1048576X product:PLJ110 model:PLJ110 device:OP5E17L1 transport_id:1")
    sys.exit(0)
if args and args[0] == "-s":
    args = args[2:]
if args and args[0] == "shell":
    args = args[1:]
cmd = " ".join(args)
if cmd == "su -c true":
    sys.exit(0 if SU else 1)
if cmd == "run-as " + PKG + " true":
    sys.exit(0 if RUNAS else 1)
m = re.search(r"echo ([A-Za-z0-9+/=]+) \| base64 -d", cmd)
if m:
    script = base64.b64decode(m.group(1)).decode()
    script = script.replace("/data/data/" + PKG + "/files", APP + "/files")
    os.chdir(APP)
    env = dict(os.environ, PATH=BIN + os.pathsep + os.environ.get("PATH", ""))
    os.execve("/bin/sh", ["/bin/sh", "-c", script], env)
sys.stderr.write("STUB-ADB-UNHANDLED: " + cmd + "\n")
sys.exit(92)
'''


class InstallIpaProfiles(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="idroid-ipa-prof-")
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.ipa = os.path.join(self.tmp, "Demo.ipa")
        info = {"CFBundleIdentifier": "dev.demo.prof", "CFBundleExecutable": "Demo",
                "CFBundleVersion": "1", "MinimumOSVersion": "18.0"}
        with zipfile.ZipFile(self.ipa, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("Payload/Demo.app/Info.plist", plistlib.dumps(info, fmt=plistlib.FMT_XML))
            z.writestr("Payload/Demo.app/Demo", thin_arm64())
        self.stub = os.path.join(self.tmp, "adb")
        Path(self.stub).write_text(STUB_ADB)
        Path(self.stub).chmod(0o755)

    def layout(self, name, device, roots):
        """device: ABSENT|EMPTY|UNREADABLE|DIR|BROKEN_LINK|SYMLINK_LOOP|DEVNULL|FIFO|SYMLINK_REGULAR|bytes/str"""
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
        elif device == "DIR":
            os.mkdir(dev)
        elif device == "BROKEN_LINK":
            os.symlink("/nonexistent-target", dev)
        elif device == "SYMLINK_LOOP":
            os.symlink("device", dev)
        elif device == "DEVNULL":
            os.symlink("/dev/null", dev)
        elif device == "FIFO":
            os.mkfifo(dev)
        elif device == "SYMLINK_REGULAR":
            Path(os.path.join(files, "target-profile")).write_bytes(b"iPhone14,7-ios18\n")
            os.symlink("target-profile", dev)
        else:
            Path(dev).write_bytes(device if isinstance(device, bytes) else device.encode())
        for r in roots:
            sub = "" if r == "root" else r + "/"
            os.makedirs(os.path.join(files, sub, "root/private/var/mobile/Media/iDroidInbox"))
        return app

    def run_script(self, app, su=False, script=None, ipa=None, timeout=15):
        env = dict(os.environ)
        env.update(STUB_APP_DATA=app, STUB_PKG=os.environ.get("IDROID_PKG", APP_ID), STUB_LOG=os.path.join(app, "stub.log"),
                   STUB_BIN=os.path.join(app, ".stubbin"), STUB_SU="1" if su else "0",
                   STUB_RUN_AS="0" if su else "1",
                   PATH=os.path.dirname(self.stub) + os.pathsep + env.get("PATH", ""))
        t0 = time.time()
        p = subprocess.run(["bash", script or str(INSTALL), ipa or self.ipa], env=env,
                           capture_output=True, text=True, timeout=timeout, cwd=app)
        return p, time.time() - t0

    def entries(self, app, prof):
        sub = "" if prof == "root" else prof + "/"
        d = os.path.join(app, "files", sub, "root/private/var/mobile/Media/iDroidInbox")
        if not os.path.isdir(d):
            return []
        return [n for n in os.listdir(d) if n not in (".wake", ".results")]

    def no_writes(self, app):
        files = os.path.join(app, "files")
        for base, dirs, names in os.walk(files):
            for n in names:
                rel = os.path.relpath(os.path.join(base, n), files)
                if n.endswith(".part") or rel.startswith("iDroidInstallTransactions/"):
                    return False
                if "iDroidInbox" in rel and n not in (".wake",):
                    return False
            for d in dirs:
                if d.endswith(".part") or d == ".results":
                    return False
        return True

    def no_residue(self, app):
        """Success case: no .part/.results/transactions and no stray inbox files (payload ok)."""
        files = os.path.join(app, "files")
        for base, dirs, names in os.walk(files):
            for n in names:
                rel = os.path.relpath(os.path.join(base, n), files)
                if n.endswith(".part") or rel.startswith("iDroidInstallTransactions/"):
                    return False
                if "iDroidInbox" in rel and n not in (".wake",):
                    if "/Payload/" not in "/" + rel:
                        return False
            for d in dirs:
                if d.endswith(".part") or d == ".results":
                    return False
        return True

    def assert_delivered(self, app, prof):
        e = self.entries(app, prof)
        total = sum(len(self.entries(app, p)) for p in ("root", "ios18", "pad"))
        self.assertEqual(len(e), 1, (prof, e, total))
        self.assertTrue(os.path.isdir(os.path.join(
            app, "files", "" if prof == "root" else prof + "/",
            "root/private/var/mobile/Media/iDroidInbox", e[0], "Payload/Demo.app")))
        self.assertTrue(self.no_residue(app))

    def assert_rejected(self, app, needle):
        self.assertFalse(self.entries(app, "root"))
        self.assertFalse(self.entries(app, "ios18"))
        self.assertFalse(self.entries(app, "pad"))
        self.assertTrue(self.no_writes(app))
        return needle

    def test_profiles(self):
        for name, dev, roots, prof in [
            ("ios18", "iPhone14,7-ios18", ["ios18"], "ios18"),
            ("ios18-absent-default", "ABSENT", ["ios18"], "ios18"),
            ("ios18-crlf", b"iPhone14,7-ios18\r\n", ["ios18"], "ios18"),
            ("ios18-surrounded", b"  \tiPhone14,7-ios18  \r\n", ["ios18"], "ios18"),
            ("symlink-regular", "SYMLINK_REGULAR", ["ios18"], "ios18"),
        ]:
            with self.subTest(name):
                app = self.layout(name, dev, roots)
                p, _ = self.run_script(app)
                self.assertEqual(p.returncode, 0, p.stderr)
                self.assert_delivered(app, prof)

    def test_rejections(self):
        cases = [
            ("legacy-iphone", "iPhone14,7", ["root"], "unsupported iDroid device profile 'iPhone14,7'"),
            ("legacy-ipad", "iPad14,1", ["pad"], "unsupported iDroid device profile 'iPad14,1'"),
            ("internal-space", "iPhone 14,7", ["root", "ios18"], "unsupported iDroid device profile 'iPhone 14,7'"),
            ("internal-newline", b"iPhone14,7\nios18", ["root", "ios18"], "unsupported iDroid device profile"),
            ("unknown", "iPhone99,9", ["root", "ios18", "pad"], "unsupported iDroid device profile 'iPhone99,9'"),
            ("empty", "EMPTY", ["root", "ios18"], "empty iDroid device profile"),
            ("whitespace-only", b"   \r\n\t ", ["root", "ios18"], "empty iDroid device profile"),
            ("unreadable", "UNREADABLE", ["root", "ios18"], "cannot read iDroid device profile"),
            ("device-dir", "DIR", ["root", "ios18"], "cannot read iDroid device profile"),
            ("broken-symlink", "BROKEN_LINK", ["root", "ios18"], "cannot read iDroid device profile"),
            ("symlink-loop", "SYMLINK_LOOP", ["root", "ios18"], "cannot read iDroid device profile"),
            ("devnull", "DEVNULL", ["root", "ios18"], "cannot read iDroid device profile"),
            ("missing-rootfs", "iPhone14,7-ios18", ["root"], "not initialized for device profile 'iPhone14,7-ios18'"),
        ]
        for name, dev, roots, needle in cases:
            with self.subTest(name):
                app = self.layout(name, dev, roots)
                p, _ = self.run_script(app)
                self.assertNotEqual(p.returncode, 0, (name, p.stdout, p.stderr))
                self.assertIn("error:", p.stderr)
                self.assertIn(needle, p.stderr)
                self.assert_rejected(app, needle)

    def test_fifo_does_not_block(self):
        app = self.layout("fifo", "FIFO", ["root", "ios18"])
        p, elapsed = self.run_script(app, timeout=10)
        self.assertNotEqual(p.returncode, 0)
        self.assertLess(elapsed, 5, "FIFO device file must be rejected before reading")
        self.assertIn("cannot read iDroid device profile", p.stderr)
        self.assert_rejected(app, "")

    def test_multi_root_selection(self):
        for name, dev, prof in [
            ("multi-ios18", "iPhone14,7-ios18", "ios18"),
            ("multi-absent", "ABSENT", "ios18"),
        ]:
            with self.subTest(name):
                app = self.layout(name, dev, ["root", "ios18", "pad"])
                p, _ = self.run_script(app)
                self.assertEqual(p.returncode, 0, p.stderr)
                self.assert_delivered(app, prof)

    def test_su_home_dir_owner(self):
        for name, dev, prof in [("su-ios18", "iPhone14,7-ios18", "ios18")]:
            with self.subTest(name):
                app = self.layout(name, dev, ["root", "ios18", "pad"])
                p, _ = self.run_script(app, su=True)
                self.assertEqual(p.returncode, 0, p.stderr)
                self.assert_delivered(app, prof)
                stat_log = Path(app + "/stub.log.stat").read_text()
                chown_log = Path(app + "/stub.log.chown").read_text()
                self.assertIn("files/%s" % prof, stat_log)
                self.assertIn("chown 501:501 ", chown_log)
                self.assertIn("files/%s/root/private/var/mobile/Media/iDroidInbox" % prof, chown_log)
                self.assertIn("chown -R 501:501 ", chown_log)
                for other in {"root", "ios18", "pad"} - {prof}:
                    self.assertNotIn("files/%s/" % other, chown_log)

    def test_custom_application_id(self):
        old = os.environ.get("IDROID_PKG")
        os.environ["IDROID_PKG"] = "org.example.custom"
        self.addCleanup(lambda: os.environ.pop("IDROID_PKG", None) if old is None else os.environ.__setitem__("IDROID_PKG", old))
        app = self.layout("custom-pkg", "iPhone14,7-ios18", ["ios18"])
        p, _ = self.run_script(app)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assert_delivered(app, "ios18")
        self.assertIn("run-as org.example.custom", Path(app, "stub.log").read_text())

    def test_preflight_runs_before_adb(self):
        app = self.layout("preflight", "iPhone14,7-ios18", ["ios18"])
        bad = os.path.join(self.tmp, "bad.ipa")
        Path(bad).write_text("not a zip")
        p, _ = self.run_script(app, ipa=bad)
        self.assertNotEqual(p.returncode, 0)
        self.assertFalse(os.path.exists(os.path.join(app, "stub.log")), "adb must not run before preflight")
        self.assert_rejected(app, "")


if __name__ == "__main__":
    unittest.main(verbosity=2)
