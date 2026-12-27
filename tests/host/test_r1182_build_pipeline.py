#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Offline checks for the R118.2 unified Preview APK build pipeline (no device, no build)."""

import hashlib
import json
import re
import sys
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]


class BuildPipelineTest(unittest.TestCase):
    def setUp(self):
        self.script = (REPO / "scripts/build-preview-apk.py").read_text(encoding="utf-8")
        self.manifest = json.loads((REPO / "manifests/r118.2-prebuilt-components.json").read_text(encoding="utf-8"))

    def test_no_historical_experiment_or_personal_path_dependency(self):
        for forbidden in ("/Users/", "evidence-r118", "1270", "F18droid-R118D2", "64f50356"):
            self.assertNotIn(forbidden, self.script, f"pipeline still references {forbidden}")
        self.assertNotIn("libgpuhost", self.script.replace("libgpuhost.so", ""))  # no old hash pin
        self.assertNotIn("panel_bytes == base_panel", self.script)

    def test_reuses_official_build_tools_and_rebuilds_changed_components(self):
        for needed in ("scripts/build.sh", "scripts/build-apk.sh", "scripts/build-gpu.sh",
                       "manifests/r118.2-prebuilt-components.json", "libvulkan_freedreno.so"):
            self.assertIn(needed, self.script)
        build_apk = (REPO / "scripts/build-apk.sh").read_text(encoding="utf-8")
        self.assertIn("generate-approved-build-hashes.py", build_apk)
        self.assertIn("experimental/host/java", build_apk)
        self.assertIn("build/camera/idroid-h13isp.dylib", build_apk)
        build_gpu = (REPO / "scripts/build-gpu.sh").read_text(encoding="utf-8")
        self.assertIn("set -- lib bundle host driver", build_gpu)

    def test_prebuilt_manifest_is_complete_and_has_pins(self):
        self.assertEqual(self.manifest["schema"], "f18droid-prebuilt-components-v1")
        self.assertEqual(self.manifest["source_apk"]["versionCode"], 1298)
        self.assertRegex(self.manifest["source_apk"]["sha256"], r"^[0-9a-f]{64}$")
        self.assertEqual(self.manifest["upstream_pins"]["mesa"]["commit"],
                         "fe24cbaefe403aad62f8f4705612a68cbf68cc9a")
        ids = set()
        groups = set()
        for comp in self.manifest["components"]:
            self.assertRegex(comp["sha256"], r"^[0-9a-f]{64}$")
            if comp["id"] == "gpu-bundle:reims-graphics.bundle/wire-version-3":
                self.assertEqual(comp["size"], 0)  # legitimate empty version marker
            else:
                self.assertGreater(comp["size"], 0)
            self.assertTrue(comp["apk_path"].startswith(("lib/", "assets/")))
            self.assertTrue(comp["stage_path"].startswith("build/"))
            self.assertEqual(comp["origin"], "prebuilt-verified")
            self.assertIn(comp["group"], ("gpu-host", "gpu-bundle", "guest-camera",
                                          "guest-installer", "guest-dns", "guest-audio",
                                          "guest-installer-share"))
            self.assertNotIn(comp["id"], ids)
            ids.add(comp["id"])
            groups.add(comp["group"])
        self.assertIn("gpu-host", groups)
        self.assertIn("gpu-bundle", groups)
        self.assertIn("guest-audio", groups)
        self.assertIn("guest-installer-share", groups)

    def test_verification_covers_signature_identity_and_provenance(self):
        for token in ("EXPECTED_CERT_SHA256", "apksigner", "zipalign", "dump badging",
                      "shortcuts.xml", "targetPackage", "Turnip, libvulkan_freedreno.so",
                      "output_sha256", "upstream_pins", "rebuilt_from_source"):
            self.assertIn(token, self.script)

    def test_manifest_source_apk_sha_matches_baseline_when_provided(self):
        baseline = REPO.parent.parent / "evidence-r118.1.1/F18droid-R118.1.1-Preview-candidate.apk"
        if not baseline.is_file():
            self.skipTest("baseline 1298 APK not present beside this worktree")
        digest = hashlib.sha256(baseline.read_bytes()).hexdigest()
        self.assertEqual(digest, self.manifest["source_apk"]["sha256"])


if __name__ == "__main__":
    unittest.main(verbosity=2)